#include "core/json.hpp"

#include <cstddef>

namespace smartmine::json {

namespace {

constexpr int kMaxDepth = 16;

inline bool isDigit(char ch)
{
    return ch >= '0' && ch <= '9';
}

inline bool isHex(char ch)
{
    return isDigit(ch) || (ch >= 'a' && ch <= 'f') || (ch >= 'A' && ch <= 'F');
}

inline bool isSpace(char ch)
{
    return ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r';
}

// 扫描位置。ok 为 false 表示语法错误。
struct Cursor {
    std::string_view text;
    size_t pos = 0;
    int depth = 0;
    bool ok = true;
};

void skipSpace(Cursor &c)
{
    while (c.pos < c.text.size() && isSpace(c.text[c.pos])) {
        ++c.pos;
    }
}

bool value(Cursor &c);

bool string(Cursor &c)
{
    // 进入时 text[pos] 是开头的引号。
    ++c.pos;
    while (c.pos < c.text.size()) {
        const char ch = c.text[c.pos];
        if (ch == '"') {
            ++c.pos;
            return true;
        }
        if (static_cast<unsigned char>(ch) < 0x20) {
            return c.ok = false;  // 控制字符必须转义
        }
        if (ch != '\\') {
            ++c.pos;
            continue;
        }
        ++c.pos;
        if (c.pos >= c.text.size()) {
            return c.ok = false;
        }
        const char escape = c.text[c.pos];
        if (escape == 'u') {
            if (c.pos + 4 >= c.text.size()) {
                return c.ok = false;
            }
            for (int n = 1; n <= 4; ++n) {
                if (!isHex(c.text[c.pos + n])) {
                    return c.ok = false;
                }
            }
            c.pos += 5;
        } else if (escape == '"' || escape == '\\' || escape == '/' || escape == 'b' ||
                   escape == 'f' || escape == 'n' || escape == 'r' || escape == 't') {
            ++c.pos;
        } else {
            return c.ok = false;
        }
    }
    return c.ok = false;
}

bool number(Cursor &c)
{
    const std::string_view text = c.text;
    size_t pos = c.pos;
    if (pos < text.size() && text[pos] == '-') {
        ++pos;
    }
    if (pos >= text.size()) {
        return c.ok = false;
    }
    if (text[pos] == '0') {
        ++pos;  // 不允许前导零
    } else if (text[pos] >= '1' && text[pos] <= '9') {
        while (pos < text.size() && isDigit(text[pos])) {
            ++pos;
        }
    } else {
        return c.ok = false;
    }
    if (pos < text.size() && text[pos] == '.') {
        ++pos;
        if (pos >= text.size() || !isDigit(text[pos])) {
            return c.ok = false;
        }
        while (pos < text.size() && isDigit(text[pos])) {
            ++pos;
        }
    }
    if (pos < text.size() && (text[pos] == 'e' || text[pos] == 'E')) {
        ++pos;
        if (pos < text.size() && (text[pos] == '+' || text[pos] == '-')) {
            ++pos;
        }
        if (pos >= text.size() || !isDigit(text[pos])) {
            return c.ok = false;
        }
        while (pos < text.size() && isDigit(text[pos])) {
            ++pos;
        }
    }
    c.pos = pos;
    return true;
}

bool literal(Cursor &c, std::string_view word)
{
    if (c.text.size() - c.pos < word.size() || std::string_view(c.text.data() + c.pos, word.size()) != word) {
        return c.ok = false;
    }
    c.pos += word.size();
    return true;
}

// 推进过一个完整值，同时完成校验。成功后 pos 位于该值之后。
bool value(Cursor &c)
{
    skipSpace(c);
    if (c.pos >= c.text.size()) {
        return c.ok = false;
    }
    const char ch = c.text[c.pos];
    if (ch == '{' || ch == '[') {
        if (c.depth >= kMaxDepth) {
            return c.ok = false;
        }
        const char close = ch == '{' ? '}' : ']';
        ++c.pos;
        ++c.depth;
        skipSpace(c);
        if (c.pos < c.text.size() && c.text[c.pos] == close) {
            ++c.pos;
            --c.depth;
            return true;
        }
        for (;;) {
            skipSpace(c);  // 开头或逗号之后的空白；逗号后直接是结束括号会在下面因缺少成员而失败
            if (ch == '{') {
                if (c.pos >= c.text.size() || c.text[c.pos] != '"' || !string(c)) {
                    return false;
                }
                skipSpace(c);
                if (c.pos >= c.text.size() || c.text[c.pos] != ':') {
                    return c.ok = false;
                }
                ++c.pos;
            }
            if (!value(c)) {
                return false;
            }
            skipSpace(c);
            if (c.pos >= c.text.size()) {
                return c.ok = false;
            }
            if (c.text[c.pos] == ',') {
                ++c.pos;
                continue;
            }
            if (c.text[c.pos] == close) {
                ++c.pos;
                --c.depth;
                return true;
            }
            return c.ok = false;
        }
    }
    if (ch == '"') {
        return string(c);
    }
    if (ch == 't') {
        return literal(c, "true");
    }
    if (ch == 'f') {
        return literal(c, "false");
    }
    if (ch == 'n') {
        return literal(c, "null");
    }
    return number(c);
}

Type typeOf(char first)
{
    switch (first) {
    case '{':  return Type::Object;
    case '[':  return Type::Array;
    case '"':  return Type::String;
    case 't':  return Type::True;
    case 'f':  return Type::False;
    default:   return Type::Number;
    }
}

}  // 匿名命名空间

bool isValid(std::string_view text)
{
    Cursor c{text};
    if (!value(c)) {
        return false;
    }
    skipSpace(c);
    return c.pos == text.size();
}

Object::Object(std::string_view text)
    : text_(text)
{
    pos_ = 1;  // 跳过 '{'
}

bool Object::next(Member &member)
{
    if (done_) {
        return false;
    }
    Cursor c{text_, pos_};
    skipSpace(c);
    if (first_) {
        first_ = false;
        if (c.pos < text_.size() && text_[c.pos] == '}') {
            done_ = true;
            return false;
        }
    } else {
        if (c.pos >= text_.size() || text_[c.pos] != ',') {
            done_ = true;
            return false;
        }
        ++c.pos;
        skipSpace(c);
    }
    const size_t keyStart = c.pos + 1;  // 跳过开头的引号
    if (c.pos >= text_.size() || text_[c.pos] != '"' || !string(c)) {
        done_ = true;
        return false;
    }
    member.key = {text_.data() + keyStart, c.pos - 1 - keyStart};
    skipSpace(c);
    if (c.pos >= text_.size() || text_[c.pos] != ':') {
        done_ = true;
        return false;
    }
    ++c.pos;
    skipSpace(c);  // 值的原文从第一个非空白字符开始
    const size_t valueStart = c.pos;
    if (!value(c)) {
        done_ = true;
        return false;
    }
    member.raw = {text_.data() + valueStart, c.pos - valueStart};
    member.type = typeOf(text_[valueStart]);
    pos_ = c.pos;
    return true;
}

bool parseInt(std::string_view raw, int &value)
{
    size_t pos = 0;
    bool negative = false;
    if (pos < raw.size() && raw[pos] == '-') {
        negative = true;
        ++pos;
    }
    if (pos >= raw.size()) {
        return false;
    }
    constexpr int kMax = 2147483647;
    int result = 0;
    for (; pos < raw.size(); ++pos) {
        const char ch = raw[pos];
        if (!isDigit(ch)) {
            return false;  // 带小数点或指数的数字不是 int
        }
        const int digit = ch - '0';
        if (result > (kMax - digit) / 10) {
            return false;
        }
        result = result * 10 + digit;
    }
    value = negative ? -result : result;
    return true;
}

}  // namespace smartmine::json
