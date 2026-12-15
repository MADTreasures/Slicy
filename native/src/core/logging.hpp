// Routes the log output of the slicing engine: to logcat on Android, to stderr elsewhere.
#pragma once

namespace slicy {

// Installs the log sink once. Without it the engine's messages would go to stdout.
void install_log_sink();

} // namespace slicy
