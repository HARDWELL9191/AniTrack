// Linux: is every picture of the page drawn whole? (src-tauri/vendor/wry, draw_whole)
// Preloaded into the app. In WebKit's page process it looks at every clearing of the page's picture over a video, and
// says how many were cut down to a part of it: "[whole] 120 whole, 0 cut".
#define _GNU_SOURCE
#include <dlfcn.h>
#include <pthread.h>
#include <stdio.h>
#include <string.h>
#include <sys/prctl.h>
#include <unistd.h>

enum { COLOR = 0x4000, SCISSOR_TEST = 0x0C11, SCISSOR_BOX = 0x0C10, VIEWPORT = 0x0BA2 };
static void (*real_clear)(unsigned);
static unsigned char (**is_enabled)(unsigned);
static void (**get)(unsigned, int *);
static int whole, cut;

static void clear(unsigned what) {
  char thread[17] = "";
  prctl(PR_GET_NAME, thread);
  if (what == COLOR && strstr(thread, "Compositor")) { // (the thread that puts the page together; the others draw its pieces)
    int box[4] = {0}, view[4] = {0};
    (*get)(SCISSOR_BOX, box);
    (*get)(VIEWPORT, view);
    if ((*is_enabled)(SCISSOR_TEST) && (box[2] < view[2] || box[3] < view[3])) cut++;
    else whole++;
  }
  real_clear(what);
}

static void *watch(void *unused) {
  void (**entry)(unsigned);
  while (!(entry = dlsym(RTLD_DEFAULT, "epoxy_glClear"))) usleep(20000);
  is_enabled = dlsym(RTLD_DEFAULT, "epoxy_glIsEnabled");
  get = dlsym(RTLD_DEFAULT, "epoxy_glGetIntegerv");
  sleep(2); // (its first call looks up the real one)
  real_clear = *entry;
  *entry = clear;
  for (;;) {
    sleep(2);
    fprintf(stderr, "[whole] %d whole, %d cut\n", whole, cut);
  }
  return unused;
}

__attribute__((constructor)) static void start(void) {
  char name[17] = "";
  prctl(PR_GET_NAME, name);
  pthread_t t;
  if (!strncmp(name, "WebKitWeb", 9)) pthread_create(&t, 0, watch, 0);
}
