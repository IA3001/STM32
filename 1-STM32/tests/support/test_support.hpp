#pragma once

// 宿主机测试的最小支撑：用例注册、断言和失败报告。不依赖任何第三方测试框架，
// 核心源码也不包含本文件。

#include <cstdint>
#include <sstream>
#include <string>
#include <string_view>
#include <type_traits>
#include <vector>

namespace smartmine::test {

struct TestCase {
    const char *name;
    void (*run)();
};

struct Report {
    int failed = 0;
    int passed = 0;
    const char *current = nullptr;
};

std::vector<TestCase> &registry();
Report &report();
int registerTest(const char *name, void (*run)());
void record(bool ok, const std::string &what, const char *file, int line);

// 断言失败时把值变成文字。整型和布尔单独处理，其余类型要求可写到 std::ostream。
template <class T>
std::enable_if_t<!std::is_integral_v<T>, std::string> str(const T &value)
{
    std::ostringstream out;
    out << value;
    return out.str();
}

inline std::string str(bool value)
{
    return value ? "true" : "false";
}

inline std::string str(const char *value)
{
    return value == nullptr ? std::string("null") : "\"" + std::string(value) + "\"";
}

inline std::string str(std::string_view value)
{
    return "\"" + std::string(value) + "\"";
}

template <class T>
std::enable_if_t<std::is_integral_v<T> && !std::is_same_v<T, bool>, std::string> str(const T &value)
{
    return std::to_string(static_cast<long long>(value));
}

}  // smartmine::test

#define SMARTMINE_TEST_JOIN(a, b) a##b

// 定义一个用例：TEST(boot_keeps_drive_locked) { CHECK(...); }
#define TEST(name)                                                              \
    static void SMARTMINE_TEST_JOIN(smartmine_test_, name)();                   \
    [[maybe_unused]] static const int SMARTMINE_TEST_JOIN(smartmine_case_, name) = \
        ::smartmine::test::registerTest(#name, &SMARTMINE_TEST_JOIN(smartmine_test_, name)); \
    static void SMARTMINE_TEST_JOIN(smartmine_test_, name)()

#define CHECK(condition)                                                        \
    do {                                                                        \
        const bool ok = (condition);                                            \
        ::smartmine::test::record(ok, ok ? std::string() : "CHECK(" #condition ")", \
                                  __FILE__, __LINE__);                          \
    } while (false)

#define CHECK_EQ(actual, expected)                                              \
    do {                                                                        \
        const auto smartmine_actual = (actual);                                 \
        const auto smartmine_expected = (expected);                             \
        const bool smartmine_ok = smartmine_actual == smartmine_expected;       \
        ::smartmine::test::record(                                              \
            smartmine_ok,                                                       \
            smartmine_ok ? std::string()                                        \
                         : "CHECK_EQ(" #actual ", " #expected "): 实际 " +       \
                               ::smartmine::test::str(smartmine_actual) + "，期望 " + \
                               ::smartmine::test::str(smartmine_expected),      \
            __FILE__, __LINE__);                                                \
    } while (false)
