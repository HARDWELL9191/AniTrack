"""Which synopsis model ranks similar anime better: JellyReco's bge-small-en-v1.5 or a newer one?

Ground truth: AniList's user-voted recommendations ("if you liked X, watch Y") among ~300 popular
anime. Each show's text is built exactly like the app (title. genres. top 8 tags. ~500 characters
of synopsis), cut to 128 tokens like the app. Each model ranks every show's neighbours; we score
how high the recommended shows land. Also: CPU speed per show and model size.
"""
import json, math, os, re, statistics, time, urllib.error, urllib.request

import numpy as np

SEQ = 128
POOL_PAGES = 6  # 50 per page


def anilist(query, variables):
    for attempt in range(6):
        req = urllib.request.Request("https://graphql.anilist.co", data=json.dumps({"query": query, "variables": variables}).encode(),
                                     headers={"Content-Type": "application/json", "Accept": "application/json",
                                              "User-Agent": "JellyReco-model-compare/1.0 (+https://github.com/HARDWELL9191/AniTrack)"})
        try:
            with urllib.request.urlopen(req, timeout=60) as r:
                return json.load(r)["data"]
        except urllib.error.HTTPError as e:  # rate limit: wait and retry
            print("AniList retry", attempt, e, e.read()[:300], flush=True)
            time.sleep(20)
        except Exception as e:
            print("AniList retry", attempt, e, flush=True)
            time.sleep(20)
    raise SystemExit("AniList unreachable")


Q = """query($page:Int){ Page(page:$page, perPage:50){ media(type:ANIME, sort:POPULARITY_DESC, format_in:[TV,MOVIE,ONA], isAdult:false){
  id title{english romaji} description(asHtml:false) genres tags{name rank isMediaSpoiler}
  relations{ edges{ node{ id } } }
  recommendations(sort:RATING_DESC, perPage:15){ nodes{ rating mediaRecommendation{ id } } } } } }"""


def load_pool():
    cache = "pool.json"
    if os.path.exists(cache):
        return json.load(open(cache))
    media = []
    for p in range(1, POOL_PAGES + 1):
        media += anilist(Q, {"page": p})["Page"]["media"]
        time.sleep(3)
    json.dump(media, open(cache, "w"))
    return media


def text_of(m):
    # The app: `${Name}. ${genres}. ${tags first 8}. ${overview 500 chars}`
    name = m["title"]["english"] or m["title"]["romaji"]
    tags = [t["name"] for t in sorted(m["tags"], key=lambda t: -t["rank"]) if not t["isMediaSpoiler"]][:8]
    ov = re.sub(r"<[^>]+>", " ", m["description"] or "")
    ov = re.sub(r"\(Source:.*?\)", "", ov)
    ov = re.sub(r"\s+", " ", ov).strip()[:500]
    return f"{name}. {', '.join(m['genres'])}. {', '.join(tags)}. {ov}"


def synopsis_only(m):
    ov = re.sub(r"<[^>]+>", " ", m["description"] or "")
    return re.sub(r"\s+", " ", ov).strip()[:500]


# ---------------- models ----------------

def st_model(name, prompt=None, **kw):
    from sentence_transformers import SentenceTransformer
    m = SentenceTransformer(name, device="cpu", **kw)
    m.max_seq_length = SEQ
    params = sum(p.numel() for p in m.parameters())
    def enc(texts, batch=16):
        return m.encode(texts, batch_size=batch, normalize_embeddings=True, prompt=prompt, show_progress_bar=False)
    return enc, params


def onnx_gemma(repo, file):
    """EmbeddingGemma as we'd ship it: the ONNX export, run with ONNX Runtime on the CPU."""
    import onnxruntime as ort
    from huggingface_hub import hf_hub_download
    from transformers import AutoTokenizer
    path = hf_hub_download(repo, f"onnx/{file}")
    try:
        hf_hub_download(repo, f"onnx/{file}_data")
    except Exception:
        pass
    tok = AutoTokenizer.from_pretrained(repo)
    so = ort.SessionOptions(); so.intra_op_num_threads = 4
    sess = ort.InferenceSession(path, so, providers=["CPUExecutionProvider"])
    size = sum(os.path.getsize(os.path.join(os.path.dirname(path), f)) for f in os.listdir(os.path.dirname(path)) if f.startswith(file))
    prompt = "task: sentence similarity | query: "
    names = [i.name for i in sess.get_inputs()]
    def enc(texts, batch=16):
        out = []
        for i in range(0, len(texts), batch):
            t = tok([prompt + x for x in texts[i:i + batch]], padding="max_length", truncation=True, max_length=SEQ, return_tensors="np")
            feeds = {k: t[k].astype(np.int64) for k in names if k in t}
            res = sess.run(["sentence_embedding"], feeds)[0]
            out.append(res / np.linalg.norm(res, axis=1, keepdims=True))
        return np.concatenate(out)
    return enc, size


def onnx_size(repo, file):
    from huggingface_hub import hf_hub_download
    p = hf_hub_download(repo, f"onnx/{file}")
    d = os.path.dirname(p)
    return sum(os.path.getsize(os.path.join(d, f)) for f in os.listdir(d) if f.startswith(file))


# ---------------- scoring ----------------

def evaluate(vecs, queries):
    sims = vecs @ vecs.T
    np.fill_diagonal(sims, -9)
    per = []
    for qi, rel, excl in queries:
        s = sims[qi].copy()
        for e in excl:
            s[e] = -9  # sequels/prequels of the same show don't count either way
        order = np.argsort(-s)
        ranks = [int(np.where(order == r)[0][0]) + 1 for r in rel]
        r10 = sum(1 for r in ranks if r <= 10) / min(len(rel), 10)
        mrr = 1 / min(ranks)
        dcg = sum(1 / math.log2(r + 1) for r in ranks if r <= 10)
        idcg = sum(1 / math.log2(i + 2) for i in range(min(len(rel), 10)))
        per.append((r10, mrr, dcg / idcg))
    return np.array(per)


def paired_ci(a, b, n=2000, seed=0):
    rng = np.random.default_rng(seed)
    d = a - b
    boots = [d[rng.integers(0, len(d), len(d))].mean() for _ in range(n)]
    return d.mean(), np.percentile(boots, 2.5), np.percentile(boots, 97.5)


def speed(enc, texts):
    enc(texts[:4], batch=1)  # warm-up
    times = []
    for t in texts[:40]:
        s = time.perf_counter(); enc([t], batch=1); times.append(time.perf_counter() - s)
    return statistics.median(times) * 1000


def main():
    pool = load_pool()
    idx = {m["id"]: i for i, m in enumerate(pool)}
    queries = []
    for i, m in enumerate(pool):
        same = {idx[e["node"]["id"]] for e in m["relations"]["edges"] if e["node"]["id"] in idx}
        rel = [idx[n["mediaRecommendation"]["id"]] for n in m["recommendations"]["nodes"]
               if n["mediaRecommendation"] and n["mediaRecommendation"]["id"] in idx and n["rating"] >= 5 and idx[n["mediaRecommendation"]["id"]] not in same]
        if rel:
            queries.append((i, rel[:10], same))
    print(f"pool {len(pool)} anime, {len(queries)} with AniList recommendations in the pool "
          f"(avg {statistics.mean(len(q[1]) for q in queries):.1f} each)", flush=True)
    texts = [text_of(m) for m in pool]
    plain = [synopsis_only(m) for m in pool]
    print("example text:", texts[0][:300], flush=True)

    models = {}
    def add(label, make):
        try:
            s = time.time(); models[label] = make(); print(f"loaded {label} in {time.time()-s:.0f}s", flush=True)
        except Exception as e:
            print(f"::warning::{label} failed to load: {e}", flush=True)

    add("bge-small-en-v1.5 (current)", lambda: st_model("BAAI/bge-small-en-v1.5"))
    add("granite-small-english-r2", lambda: st_model("ibm-granite/granite-embedding-small-english-r2"))
    for repo in ["onnx-community/embeddinggemma-300m-ONNX"]:
        add("EmbeddingGemma-300m fp32 (ONNX)", lambda r=repo: onnx_gemma(r, "model.onnx"))
        add("EmbeddingGemma-300m int8 (ONNX)", lambda r=repo: onnx_gemma(r, "model_quantized.onnx"))
        add("EmbeddingGemma-300m q4 (ONNX)", lambda r=repo: onnx_gemma(r, "model_q4.onnx"))
    add("harrier-oss-v1-270m", lambda: st_model("microsoft/harrier-oss-v1-270m", prompt="Instruct: Retrieve semantically similar text\nQuery: "))

    bge_onnx = None
    try:
        bge_onnx = onnx_size("BAAI/bge-small-en-v1.5", "model.onnx")
    except Exception as e:
        print("bge onnx size:", e)

    results = {}
    for label, (enc, size) in models.items():
        s = time.time(); v = np.asarray(enc(texts), dtype=np.float32); t_all = time.time() - s
        vp = np.asarray(enc(plain), dtype=np.float32)
        per = evaluate(v, queries); perp = evaluate(vp, queries)
        ms = speed(enc, texts)
        results[label] = (per, perp, ms, size)
        print(f"{label}: R@10 {per[:,0].mean():.4f}  MRR {per[:,1].mean():.4f}  nDCG@10 {per[:,2].mean():.4f} | synopsis only nDCG {perp[:,2].mean():.4f} | "
              f"{ms:.1f} ms/show (1 at a time, CPU) | all {len(texts)} in {t_all:.1f}s", flush=True)

    base = "bge-small-en-v1.5 (current)"
    print("\n=== RESULTS (AniList recommendations as ground truth; higher is better) ===")
    print(f"{'model':38} {'size':>9} {'ms/show':>8} {'R@10':>7} {'MRR':>7} {'nDCG@10':>8} {'synopsis-only nDCG':>19}")
    for label, (per, perp, ms, size) in results.items():
        sz = f"{size/1e6:.0f}M par" if label.startswith(("bge", "granite", "harrier")) else f"{size/2**20:.0f} MB"
        print(f"{label:38} {sz:>9} {ms:8.1f} {per[:,0].mean():7.4f} {per[:,1].mean():7.4f} {per[:,2].mean():8.4f} {perp[:,2].mean():19.4f}")
    if bge_onnx:
        print(f"(bge-small's shipped model.onnx is {bge_onnx/2**20:.0f} MB)")
    if base in results:
        print("\n=== vs bge-small, paired bootstrap 95% CI of the nDCG@10 difference (positive = better than bge) ===")
        for label, (per, perp, ms, size) in results.items():
            if label == base: continue
            m, lo, hi = paired_ci(per[:, 2], results[base][0][:, 2])
            wins = int((per[:, 2] > results[base][0][:, 2]).sum()); losses = int((per[:, 2] < results[base][0][:, 2]).sum())
            print(f"{label:38} {m:+.4f} [{lo:+.4f}, {hi:+.4f}]  better on {wins}, worse on {losses} of {len(per)} shows")


if __name__ == "__main__":
    main()
