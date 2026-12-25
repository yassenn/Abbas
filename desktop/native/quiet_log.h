// Desktop only, included before every source of the JNI library (see CMakeLists.txt).
// The Android sources' host logging writes warnings and errors to the terminal, and one
// of them carries a JSON parser's message, which can quote what the person wrote.
// The desktop app prints nothing about a conversation, so all of it is switched off here.
// Including logging.h first means its own definitions are not read again later.
#pragma once
#include "logging.h"

#undef LOGv
#undef LOGd
#undef LOGi
#undef LOGw
#undef LOGe
#define LOGv(...) ((void) 0)
#define LOGd(...) ((void) 0)
#define LOGi(...) ((void) 0)
#define LOGw(...) ((void) 0)
#define LOGe(...) ((void) 0)
