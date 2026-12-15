/* slicy_cli is linked statically on Android (see CMakeLists.txt) and the system's log
 * library only exists as a shared library. Send the engine's log lines to stderr instead. */
#include <stdio.h>

int __android_log_write(int priority, const char *tag, const char *text)
{
    static const char *const names[] = {"?", "?", "trace", "debug", "info", "warning", "error", "fatal", "?"};
    const char *name = (priority >= 0 && priority <= 8) ? names[priority] : "?";
    (void) tag;
    return fprintf(stderr, "[%s] %s\n", name, text ? text : "");
}
