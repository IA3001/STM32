#pragma once

// 严格 JSON（RFC 8259）校验与对象成员遍历，只依赖 <cstdint>/<string_view>。
// 不构建文档树，也不分配内存：先整段校验，再按需读取已知对象的成员。

#include <cstdint>
#include <string_view>

namespace smartmine::json {

enum class Type :uint8_t { Object, Array, String, Number, True, False, Null };

struct Member {
    std::string_view key;  // 不含引号的原始内容；带转义序列的键不会等于任何已知键名
    std::string_view raw;  // 值的原始文本
    Type type = Type::Null;
};

// 整段文本必须正好是一个 JSON 值，前后允许空白。
bool isValid(std::string_view text);

// 顺序遍历一个对象的成员。text 必须已通过 isValid 且正好是一个对象。
class Object {
public:
    explicit Object(std::string_view text);

    // 读取下一个成员；成员用完或对象格式损坏时返回 false。
    bool next(Member &member);

private:
    std::string_view text_;
    size_t pos_ = 0;
    bool first_ = true;
    bool done_ = false;
};

// 按契约 2.1 的 int 规则解析数字：不带小数点和指数的十进制整数，且不溢出。
bool parseInt(std::string_view raw, int &value);

}  // namespace smartmine::json
