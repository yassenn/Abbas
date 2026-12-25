// Desktop only: keeps llama.cpp's helper library from writing its diagnostics to the
// terminal. The Android app never shows them either (they are not routed to its log),
// and the desktop app must not print anything about a conversation.
#include "log.h"

namespace {
struct QuietCommonLog {
    QuietCommonLog() { common_log_set_verbosity_thold(-1); }
} quiet_common_log;
}
