#include "iotda_ambient_command.hpp"

#include "core_json.h"

namespace Iotda {

bool parseAmbientCommand(std::string_view json, bool &enabled)
{
    if (JSON_Validate(json.data(), json.size()) != JSONSuccess) {
        return false;
    }

    bool hasService = false;
    bool hasCommand = false;
    bool hasState = false;
    bool nextState = false;
    size_t start = 0;
    size_t next = 0;
    JSONPair_t field{};
    JSONStatus_t status;
    while ((status = JSON_Iterate(json.data(), json.size(), &start, &next, &field)) == JSONSuccess) {
        if (field.key == nullptr) {
            return false;
        }
        const std::string_view name(field.key, field.keyLength);
        const std::string_view value(field.value, field.valueLength);
        if (name == "service_id") {
            if (hasService || field.jsonType != JSONString || value != "SmartCockpit") {
                return false;
            }
            hasService = true;
        } else if (name == "command_name") {
            if (hasCommand || field.jsonType != JSONString || value != "AmbientStrip") {
                return false;
            }
            hasCommand = true;
        } else if (name == "paras") {
            if (hasState || field.jsonType != JSONObject) {
                return false;
            }
            size_t parameterStart = 0;
            size_t parameterNext = 0;
            JSONPair_t parameter{};
            if (JSON_Iterate(value.data(), value.size(), &parameterStart, &parameterNext, &parameter) != JSONSuccess ||
                std::string_view(parameter.key, parameter.keyLength) != "on" ||
                (parameter.jsonType != JSONTrue && parameter.jsonType != JSONFalse)) {
                return false;
            }
            nextState = parameter.jsonType == JSONTrue;
            if (JSON_Iterate(value.data(), value.size(), &parameterStart, &parameterNext, &parameter) != JSONNotFound) {
                return false;
            }
            hasState = true;
        } else {
            return false;
        }
    }
    if (status != JSONNotFound || !hasService || !hasCommand || !hasState) {
        return false;
    }
    enabled = nextState;
    return true;
}

}  // Iotda 命名空间
