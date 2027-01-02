// A mouse for the test: reads "move X Y", "click" and "wait MS" lines; stays plugged in until the end.
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <wayland-client.h>
#include "vp.h"
static struct zwlr_virtual_pointer_manager_v1 *mgr; static struct wl_seat *seat;
static void add(void *d, struct wl_registry *r, uint32_t n, const char *i, uint32_t v) {
  if (!strcmp(i, zwlr_virtual_pointer_manager_v1_interface.name)) mgr = wl_registry_bind(r, n, &zwlr_virtual_pointer_manager_v1_interface, 1);
  if (!strcmp(i, wl_seat_interface.name)) seat = wl_registry_bind(r, n, &wl_seat_interface, 1);
}
static void gone(void *d, struct wl_registry *r, uint32_t n) {}
static uint32_t now(void) { struct timespec t; clock_gettime(CLOCK_MONOTONIC, &t); return t.tv_sec * 1000 + t.tv_nsec / 1000000; }
int main(int c, char **v) {
  int w = atoi(v[1]), h = atoi(v[2]); char line[200]; struct wl_display *d = wl_display_connect(NULL); if (!d) return 1;
  static const struct wl_registry_listener l = { add, gone }; wl_registry_add_listener(wl_display_get_registry(d), &l, NULL); wl_display_roundtrip(d);
  if (!mgr) return 2;
  struct zwlr_virtual_pointer_v1 *p = zwlr_virtual_pointer_manager_v1_create_virtual_pointer(mgr, seat); wl_display_roundtrip(d);
  while (fgets(line, sizeof line, stdin)) {
    int x, y;
    if (sscanf(line, "move %d %d", &x, &y) == 2) { zwlr_virtual_pointer_v1_motion_absolute(p, now(), x, y, w, h); zwlr_virtual_pointer_v1_frame(p); }
    else if (!strncmp(line, "click", 5)) { for (int s = 1; s >= 0; s--) { zwlr_virtual_pointer_v1_button(p, now(), 0x110, s); zwlr_virtual_pointer_v1_frame(p); wl_display_roundtrip(d); usleep(60000); } }
    else if (sscanf(line, "wait %d", &x) == 1) usleep(x * 1000);
    wl_display_roundtrip(d);
  }
  return 0;
}
