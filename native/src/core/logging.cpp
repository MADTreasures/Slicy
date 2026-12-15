#include "logging.hpp"

#include <iostream>
#include <mutex>
#include <string>

#include <boost/core/null_deleter.hpp>
#include <boost/log/core.hpp>
#include <boost/log/expressions.hpp>
#include <boost/log/sinks/basic_sink_backend.hpp>
#include <boost/log/sinks/sync_frontend.hpp>
#include <boost/log/sinks/text_ostream_backend.hpp>
#include <boost/log/trivial.hpp>
#include <boost/make_shared.hpp>
#include <boost/shared_ptr.hpp>

#ifdef __ANDROID__
#include <android/log.h>
#endif

namespace slicy {

namespace {

namespace logging = boost::log;
namespace sinks   = boost::log::sinks;
namespace expr    = boost::log::expressions;

#ifdef __ANDROID__
class LogcatBackend : public sinks::basic_formatted_sink_backend<char, sinks::synchronized_feeding>
{
public:
    void consume(const logging::record_view &record, const string_type &message)
    {
        int priority = ANDROID_LOG_INFO;
        if (const auto severity = record[logging::trivial::severity]) {
            switch (*severity) {
            case logging::trivial::trace: priority = ANDROID_LOG_VERBOSE; break;
            case logging::trivial::debug: priority = ANDROID_LOG_DEBUG; break;
            case logging::trivial::info: priority = ANDROID_LOG_INFO; break;
            case logging::trivial::warning: priority = ANDROID_LOG_WARN; break;
            case logging::trivial::error: priority = ANDROID_LOG_ERROR; break;
            case logging::trivial::fatal: priority = ANDROID_LOG_FATAL; break;
            }
        }
        __android_log_write(priority, "SlicyEngine", message.c_str());
    }
};
#endif

} // namespace

void install_log_sink()
{
    static std::once_flag once;
    std::call_once(once, []() {
#ifdef __ANDROID__
        auto sink = boost::make_shared<sinks::synchronous_sink<LogcatBackend>>();
        sink->set_formatter(expr::stream << expr::smessage);
#else
        auto backend = boost::make_shared<sinks::text_ostream_backend>();
        backend->add_stream(boost::shared_ptr<std::ostream>(&std::clog, boost::null_deleter()));
        backend->auto_flush(true);
        auto sink = boost::make_shared<sinks::synchronous_sink<sinks::text_ostream_backend>>(backend);
        sink->set_formatter(expr::stream << "[" << logging::trivial::severity << "] " << expr::smessage);
#endif
        logging::core::get()->add_sink(sink);
    });
}

} // namespace slicy
