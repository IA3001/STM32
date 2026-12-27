#include "test_support.hpp"

#include <cstdio>
#include <cstring>

namespace smartmine::test {

std::vector<TestCase> &registry()
{
    static std::vector<TestCase> cases;
    return cases;
}

Report &report()
{
    static Report instance;
    return instance;
}

int registerTest(const char *name, void (*run)())
{
    registry().push_back({name, run});
    return 0;
}

void record(bool ok, const std::string &what, const char *file, int line)
{
    if (ok) {
        ++report().passed;
        return;
    }
    ++report().failed;
    std::printf("  失败 %s:%d: %s\n", file, line, what.c_str());
}

}  // smartmine::test

// 可选参数是子串过滤，只运行名字包含它的用例。
int main(int argc, char **argv)
{
    using namespace smartmine::test;
    const char *filter = argc > 1 ? argv[1] : nullptr;
    for (const TestCase &item : registry()) {
        if (filter != nullptr && std::strstr(item.name, filter) == nullptr) {
            continue;
        }
        report().current = item.name;
        const int before = report().failed;
        item.run();
        std::printf("%s %s\n", report().failed == before ? "通过" : "失败", item.name);
    }
    std::printf("%d 项通过，%d 项失败\n", report().passed, report().failed);
    return report().failed == 0 ? 0 : 1;
}
