package com.mine.hmi.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mine.hmi.data.VehicleTelemetry;
import java.time.Instant;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.Test;

public class IotdaApiTest {
    @Test public void usesCurrentGroupConfigForBothRequests() throws Exception {
        for (String group : new String[]{"a", "b"}) {
            String endpoint = "https://team-" + group + ".example.invalid";
            String project = "project-" + group;
            String instance = "instance-" + group;
            String device = "device-" + group;
            String token = "token-" + group;
            OkHttpClient transport = new OkHttpClient.Builder().addInterceptor(chain -> {
                var request = chain.request();
                assertEquals(token, request.header("X-Auth-Token"));
                assertEquals(instance, request.header("Instance-Id"));
                String prefix = endpoint + "/v5/iot/" + project + "/devices/" + device;
                String payload;
                if (request.method().equals("GET")) {
                    assertEquals(prefix + "/shadow", request.url().toString());
                    payload = "{\"device_id\":\"" + device + "\",\"shadow\":[{\"service_id\":\"SmartCockpit\","
                            + "\"reported\":{\"event_time\":\"20261225T120001Z\",\"properties\":{\"lampSt\":\"OFF\"}}}]}";
                } else {
                    assertEquals("POST", request.method());
                    assertEquals(prefix + "/commands", request.url().toString());
                    Buffer raw = new Buffer();
                    request.body().writeTo(raw);
                    JsonObject body = JsonParser.parseString(raw.readUtf8()).getAsJsonObject();
                    assertEquals("SmartCockpit", body.get("service_id").getAsString());
                    assertEquals("Light", body.get("command_name").getAsString());
                    String light = body.getAsJsonObject("paras").get("Light").getAsString();
                    payload = light.equals("ON") ? "{\"response\":{\"result_code\":0}}"
                                                  : "{\"response\":{\"result_code\":1}}";
                }
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(200).message("OK").body(ResponseBody.create(null, payload)).build();
            }).build();

            IotdaApi client = new IotdaApi(endpoint, project, instance, device, token, transport, transport);
            IotdaApi.Shadow sample = client.read();
            assertEquals(Instant.parse("2026-12-25T12:00:01Z"), sample.sampledAt);
            assertEquals("OFF", IotdaApi.value(sample.properties, "lampSt"));
            VehicleTelemetry state = new VehicleTelemetry(sample.sampledAt, sample.properties);
            assertFalse(state.confirmsLamp(false, sample.sampledAt, sample.sampledAt));
            assertFalse(state.confirmsLamp(false, sample.sampledAt.minusSeconds(2), sample.sampledAt.plusSeconds(1)));
            assertFalse(state.confirmsLamp(true, sample.sampledAt.minusSeconds(2), sample.sampledAt));
            assertTrue(state.confirmsLamp(false, sample.sampledAt.minusSeconds(2), sample.sampledAt));
            assertTrue(client.setLight("ON"));
            assertFalse(client.setLight("OFF"));
        }
    }
}
