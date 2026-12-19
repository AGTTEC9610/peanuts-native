// Front end on Android (front.h). The guest runs on the calling thread; the window does not pass through here: the launcher hands its Surface to the NVN → Vulkan replay
// with nxhost_set_window (engine/gfx/vk_android). Text input goes to the launcher's input box (nxhost_text_input_callback). nxhost_main takes the same arguments as dmhost on the Mac.
// The front end prepares cold Vulkan pipelines before entering the guest.
#include "../dm.h"
#include "../front.h"
#include "../android/input_android.h"
#include "../../gfx/vk_android/vk_android.h"   // prepare cold pipelines before guest entry
#include <malloc.h>
#include <stdatomic.h>
void front_run(void (*guest)(void)) {
    vka_pso_prepare_launch();   // startup waits for the cold pipeline build when a seed ships
    LOG("front end: the guest runs on this thread; presents go to the launcher's window (nxhost_set_window)");
    guest();
}
// Software keyboard input box (front.h): the launcher's dialog over the game (input_android.c, GameActivity's TextInput); the calling guest thread waits for it.
// Without the launcher's callback: -1, the caller's no-window path (cancel)
extern int g_swkbd_min_chars;   // hle_swkbd.c: this input's minimum length from ShowKeyboardArg (the applet keeps OK disabled until the text is long enough)
int front_text_input(const char *title, const char *sub, const char *guide, const char *initial, int max_chars, char *out, int out_cap) {
    return android_text_input(title, sub, guide, initial, max_chars, g_swkbd_min_chars > 0 ? g_swkbd_min_chars : 0, out, out_cap);
}
// User selector (front.h): the launcher's picker over the game (input_android.c, GameActivity's UserPicker); -2 without its callback (the host takes the preselected user)
int front_user_select(const char *const *names, const int *offered, int n, int def) { return android_user_select(names, offered, n, def); }
// Controller applet (front.h): the launcher's join screen over the game (input_android.c, GameActivity's CtrlScreen); -2 without its callback (the host answers at once)
int front_controller_support(const void *arg, int *count) { return android_controller_support(arg, count); }
// Save not written (front.h): the launcher's notice over the game (nxlaunch.c, GameActivity.saveFailed), once a run. hle_fs.c calls this on the game thread with its
// path lock held, so nothing here waits: the callback only starts a thread of the launcher's. Each later refusal keeps its own [RED] line in the log, without a notice
// (one blocked save was refused 8,290 times in one run, #3226)
static nxhost_save_failed_fn _Atomic g_sf_fn; static void *_Atomic g_sf_ctx; static atomic_int g_sf_told;
void nxhost_save_failed_callback(nxhost_save_failed_fn fn, void *ctx) { atomic_store(&g_sf_ctx, ctx); atomic_store(&g_sf_fn, fn); }
void front_save_failed(int err) {
    if (atomic_exchange(&g_sf_told, 1)) return;
    nxhost_save_failed_fn fn = atomic_load(&g_sf_fn);
    LOG("[RED] save not written (errno=%d): %s", err, fn ? "the player is told once a run (the launcher's notice)" : "no launcher notice in this build");
    if (fn) fn(atomic_load(&g_sf_ctx), err);
}
int main(int argc, char **argv);
// The launcher (app) calls this on a thread of its own with an 8 MB stack, which is not attached to ART. Heap pointer tagging goes off first: Bionic's malloc hands
// out pointers with a tag in the top byte (0xb4) since Android 11, and the host gives malloc'd blocks to the guest (its TLS and thread-local region, the libc passthrough),
// whose code may compare or mask pointers as Horizon's untagged ones. The manifest says the same (allowNativeHeapPointerTagging), this covers a launcher without it
__attribute__((visibility("default"))) int nxhost_main(int argc, char **argv) {
    if (!mallopt(M_BIONIC_SET_HEAP_TAGGING_LEVEL, M_HEAP_TAGGING_LEVEL_NONE)) LOG("[RED] heap pointer tagging could not be turned off: guest code sees tagged pointers");
    return main(argc, argv);
}
