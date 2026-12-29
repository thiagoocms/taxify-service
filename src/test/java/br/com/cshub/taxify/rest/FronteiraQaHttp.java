package br.com.cshub.taxify.rest;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** Cliente java.net.http minimo dos testes de QA da Fronteira (servidor em porta aleatoria, MySQL local). */
final class FronteiraQaHttp {

    record Resp(int status, String raw, ObjectMapper mapper) {
        JsonNode body() {
            return mapper.readTree(raw);
        }

        String code() {
            JsonNode body = body();
            return body.has("code") ? body.get("code").asText() : null;
        }

        String message() {
            JsonNode body = body();
            return body.has("message") ? body.get("message").asText() : "";
        }
    }

    private final int port;
    private final ObjectMapper json;
    private final HttpClient http = HttpClient.newHttpClient();

    FronteiraQaHttp(int port, ObjectMapper json) {
        this.port = port;
        this.json = json;
    }

    String token(ReformItSupport it, String login) throws Exception {
        String auth = Base64.getEncoder().encodeToString((it.login(login) + ":" + ReformItSupport.PASSWORD).getBytes(StandardCharsets.UTF_8));
        Resp r = send("POST", "/auth", null, "{\"auth\":\"" + auth + "\"}");
        if (r.status() != 200) {
            throw new IllegalStateException("login " + login + " -> " + r.status());
        }
        return r.body().get("token").asText();
    }

    Resp get(String path, String token) throws Exception {
        return send("GET", path, token, null);
    }

    Resp post(String path, String token, String body) throws Exception {
        return send("POST", path, token, body);
    }

    Resp put(String path, String token, String body) throws Exception {
        return send("PUT", path, token, body);
    }

    Resp send(String method, String path, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/taxify-service/api/v1" + path))
                .header("Content-Type", "application/json").header("Accept-Language", "pt-BR");
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        request.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        HttpResponse<byte[]> response = http.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
        String raw = new String(response.body(), StandardCharsets.UTF_8);
        if (response.statusCode() >= 500) {
            System.out.println("QA-5XX " + method + " " + path + " -> " + response.statusCode() + " " + raw);
        }
        return new Resp(response.statusCode(), raw, json);
    }
}
