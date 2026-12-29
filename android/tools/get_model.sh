#!/bin/bash
# The AI model for anime descriptions: BAAI's bge-small-en-v1.5 (MIT), the PC app's model, as its makers ship it.
# For the phone its numbers are stored in 8 bits instead of 32 (133 MB → 34 MB); it's checked against the full one here.
set -euo pipefail
OUT="${1:?folder}"; mkdir -p "$OUT"; W=$(mktemp -d); URL=https://huggingface.co/BAAI/bge-small-en-v1.5/resolve/main
curl -fsSL --retry 5 --retry-all-errors "$URL/onnx/model.onnx" -o "$W/full.onnx"; curl -fsSL --retry 5 --retry-all-errors "$URL/vocab.txt" -o "$OUT/vocab.txt"; curl -fsSL --retry 5 --retry-all-errors "$URL/tokenizer.json" -o "$W/tokenizer.json"
# Exactly the files that were checked and are credited.
echo "828e1496d7fabb79cfa4dcd84fa38625c0d3d21da474a00f08db0f559940cf35  $W/full.onnx
07eced375cec144d27c900241f3e339478dec958f92fddbc551f295c992038a3  $OUT/vocab.txt" | sha256sum -c
python3 -m venv "$W/v"; "$W/v/bin/pip" -q install onnx onnxruntime==1.32.0 numpy tokenizers==0.23.3
cat > "$W/small.py" <<'P'
import sys, json, numpy as np, onnxruntime as ort
from onnxruntime.quantization import quantize_dynamic, QuantType
from tokenizers import Tokenizer
full, small, words, samples = sys.argv[1:5]
quantize_dynamic(full, small, weight_type=QuantType.QInt8, per_channel=True, reduce_range=False)
tok = Tokenizer.from_file(words); tok.no_padding(); tok.enable_truncation(128)
texts = ["Attack on Titan. Action, Drama. Military, Gore. Centuries ago, mankind was slaughtered to near extinction by monstrous humanoid creatures called Titans.",
 "K-ON!. Comedy, Slice of Life. School, Band. Four girls join their school's light music club and drink tea.",
 "Mushoku Tensei: Jobless Reincarnation. Adventure, Fantasy. Isekai, Magic. A 34-year-old NEET is reborn in a world of swords and sorcery.",
 "Re:ZERO. Drama, Fantasy. Isekai, Time Loop. Subaru dies again and again to save the ones he loves.",
 "Haikyu!!. Sports, Comedy. Volleyball, School. Shoyo Hinata is small, but he wants to play at the net.",
 "Death Note. Mystery, Thriller. Detective, Crime. A student finds a notebook that kills whoever is written in it.",
 "Café & Naïve: 日本 tests — déjà vu!", "Your Lie in April. Drama, Music, Romance. Piano, Tragedy. A pianist who can't hear his own playing meets a violinist."]
def run(path):
    s = ort.InferenceSession(path, providers=["CPUExecutionProvider"]); out = []
    for t in texts:
        e = tok.encode(t); a = lambda x: np.array([x], dtype=np.int64)
        v = s.run(None, {"input_ids": a(e.ids), "attention_mask": a(e.attention_mask), "token_type_ids": a(e.type_ids)})[0][0][0]; out.append(v / np.linalg.norm(v))
    return np.array(out)
A, B = run(full), run(small); same = (A * B).sum(1); print("same direction:", same.round(4)); n = len(texts); i = np.triu_indices(n, 1)
r = np.corrcoef((A @ A.T)[i], (B @ B.T)[i])[0, 1]; print("likeness between titles, full against small:", round(float(r), 4)); assert same.min() > 0.93 and r > 0.95, "the small model isn't good enough"
# The app's own word splitter and results are checked against these.
json.dump([{"text": t, "ids": tok.encode(t).ids, "first": [round(float(x), 5) for x in B[k][:8]]} for k, t in enumerate(texts)], open(samples, "w"), ensure_ascii=False)
P
"$W/v/bin/python" -I "$W/small.py" "$W/full.onnx" "$OUT/model.onnx" "$W/tokenizer.json" "$OUT/samples.json" 2>&1 | grep -v WARNING
ls -l "$OUT"; rm -rf "$W"
