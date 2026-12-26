#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include "vp.h"
static struct zwlr_virtual_pointer_manager_v1*m;
static void g(void*d,struct wl_registry*r,uint32_t n,const char*i,uint32_t v){if(!strcmp(i,"zwlr_virtual_pointer_manager_v1"))m=wl_registry_bind(r,n,&zwlr_virtual_pointer_manager_v1_interface,1);}
static void x(void*d,struct wl_registry*r,uint32_t n){}
static uint32_t now(){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec*1000+t.tv_nsec/1000000;}
int main(){struct wl_display*d=wl_display_connect(0);struct wl_registry*r=wl_display_get_registry(d);struct wl_registry_listener l={g,x};wl_registry_add_listener(r,&l,0);wl_display_roundtrip(d);
if(!m){puts("no manager");return 1;}struct zwlr_virtual_pointer_v1*p=zwlr_virtual_pointer_manager_v1_create_virtual_pointer(m,0);wl_display_roundtrip(d);puts("mouse attached");fflush(stdout);
char s[99];while(fgets(s,99,stdin)){int a,b;if(sscanf(s,"m %d %d",&a,&b)==2)zwlr_virtual_pointer_v1_motion_absolute(p,now(),a,b,1400,900);else if(sscanf(s,"b %d",&a)==1)zwlr_virtual_pointer_v1_button(p,now(),0x110,a);zwlr_virtual_pointer_v1_frame(p);wl_display_roundtrip(d);}}
