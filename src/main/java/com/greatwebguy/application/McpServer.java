package com.greatwebguy.application;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import javafx.application.Platform;

/**
 * A Model Context Protocol server (Streamable HTTP transport, JSON responses only) that lets
 * agents read and drive the running timer. Listens on 127.0.0.1 only.
 *
 * Port: MOBTIME_MCP_PORT environment variable (default 7777); set it to "off" to disable.
 */
final class McpServer {
	static final int DEFAULT_PORT = 7777;
	private static final List<String> PROTOCOL_VERSIONS = List.of("2025-11-25", "2025-06-18", "2025-03-26",
			"2024-11-05");

	private final HttpServer http;
	private final TimeController timer;

	String url() {
		return "http://127.0.0.1:" + http.getAddress().getPort() + "/mcp";
	}

	private McpServer(HttpServer http, TimeController timer) {
		this.http = http;
		this.timer = timer;
	}

	/** Starts the server, or returns null if it is disabled or the port is unavailable. */
	static McpServer start(TimeController timer) {
		String setting = System.getenv("MOBTIME_MCP_PORT");
		int port = DEFAULT_PORT;
		if (setting != null && !setting.isBlank()) {
			if (setting.trim().equalsIgnoreCase("off")) {
				return null;
			}
			try {
				port = Integer.parseInt(setting.trim());
			} catch (NumberFormatException e) {
				System.out.println("Invalid MOBTIME_MCP_PORT '" + setting + "', using " + DEFAULT_PORT);
			}
		}
		try {
			HttpServer http = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 0);
			McpServer server = new McpServer(http, timer);
			http.createContext("/mcp", server::handle);
			http.start();
			System.out.println("MCP server listening on http://127.0.0.1:" + port + "/mcp");
			return server;
		} catch (IOException e) {
			System.out.println("Unable to start MCP server on port " + port + ": " + e);
			return null;
		}
	}

	void stop() {
		http.stop(0);
	}

	private void handle(HttpExchange ex) throws IOException {
		try (ex) {
			if (!isAllowedOrigin(ex.getRequestHeaders().getFirst("Origin"))) {
				send(ex, 403, null);
				return;
			}
			if (!"POST".equals(ex.getRequestMethod())) {
				ex.getResponseHeaders().set("Allow", "POST");
				send(ex, 405, null);
				return;
			}
			String body;
			try (InputStream in = ex.getRequestBody()) {
				body = new String(in.readAllBytes(), StandardCharsets.UTF_8);
			}
			Object message;
			try {
				message = Json.parse(body);
			} catch (IllegalArgumentException e) {
				send(ex, 400, error(null, -32700, "Parse error: " + e.getMessage()));
				return;
			}
			if (!(message instanceof Map<?, ?> request) || !request.containsKey("method")) {
				if (message instanceof Map<?, ?> m && !m.containsKey("method")) {
					// A response or notification from the client; nothing to do.
					send(ex, 202, null);
				} else {
					send(ex, 400, error(null, -32600, "Invalid request"));
				}
				return;
			}
			if (!request.containsKey("id")) {
				send(ex, 202, null); // notification
				return;
			}
			Object id = request.get("id");
			try {
				Object result = dispatch(String.valueOf(request.get("method")), asMap(request.get("params")));
				Map<String, Object> response = new LinkedHashMap<>();
				response.put("jsonrpc", "2.0");
				response.put("id", id);
				response.put("result", result);
				send(ex, 200, response);
			} catch (RpcException e) {
				send(ex, 200, error(id, e.code, e.getMessage()));
			}
		} catch (RuntimeException e) {
			e.printStackTrace();
		}
	}

	static boolean isAllowedOrigin(String origin) {
		if (origin == null) {
			return true;
		}
		try {
			String host = URI.create(origin).getHost();
			return "localhost".equals(host) || "127.0.0.1".equals(host) || "[::1]".equals(host);
		} catch (IllegalArgumentException e) {
			return false;
		}
	}

	private static void send(HttpExchange ex, int status, Object json) throws IOException {
		if (json == null) {
			ex.sendResponseHeaders(status, -1);
			return;
		}
		byte[] bytes = Json.write(json).getBytes(StandardCharsets.UTF_8);
		ex.getResponseHeaders().set("Content-Type", "application/json");
		ex.sendResponseHeaders(status, bytes.length);
		try (OutputStream out = ex.getResponseBody()) {
			out.write(bytes);
		}
	}

	private static Map<String, Object> error(Object id, int code, String message) {
		Map<String, Object> err = new LinkedHashMap<>();
		err.put("code", code);
		err.put("message", message);
		Map<String, Object> response = new LinkedHashMap<>();
		response.put("jsonrpc", "2.0");
		response.put("id", id);
		response.put("error", err);
		return response;
	}

	private Object dispatch(String method, Map<String, Object> params) throws RpcException {
		switch (method) {
		case "initialize":
			return initialize(params);
		case "ping":
			return Map.of();
		case "tools/list":
			return Map.of("tools", toolDefinitions());
		case "tools/call":
			return callTool(params);
		default:
			throw new RpcException(-32601, "Method not found: " + method);
		}
	}

	private Map<String, Object> initialize(Map<String, Object> params) {
		Object requested = params.get("protocolVersion");
		String version = PROTOCOL_VERSIONS.contains(requested) ? (String) requested : PROTOCOL_VERSIONS.get(0);
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("protocolVersion", version);
		result.put("capabilities", Map.of("tools", Map.of()));
		result.put("serverInfo", Map.of("name", "mobtime", "version", "1.7.8"));
		result.put("instructions", "Controls the MobTime mob programming timer running on this computer. "
				+ "The typer is at the keyboard, the talker navigates. Call get_status to see the current state.");
		return result;
	}

	// ---- tools ----

	private static List<Object> toolDefinitions() {
		List<Object> tools = new ArrayList<>();
		tools.add(tool("get_status",
				"Get the timer state (stopped, running, paused, or rotate), time remaining, turn length, "
						+ "current typer/talker/next person, the rotation, and whether sound is muted.",
				Map.of(), List.of(), true));
		tools.add(tool("start_timer", "Start the current typer's turn, or resume it if paused.", Map.of(), List.of(),
				false));
		tools.add(tool("pause_timer", "Pause the running timer (also silences the rotate reminder).", Map.of(),
				List.of(), false));
		tools.add(tool("stop_timer", "Stop and reset the timer without changing whose turn it is.", Map.of(),
				List.of(), false));
		tools.add(tool("skip_turn", "Skip to the next person in the rotation and reset the timer.", Map.of(),
				List.of(), false));
		tools.add(tool("set_turn_length", "Set the length of each turn in minutes. Takes effect on the next start.",
				Map.of("minutes", Map.of("type", "integer", "minimum", 1, "maximum", 20)), List.of("minutes"),
				false));
		tools.add(tool("set_rotation",
				"Replace the rotation with the given names, in order. A name of \"break\" acts as a break. "
						+ "The current typer keeps their turn if they are still in the list.",
				Map.of("names", Map.of("type", "array", "items", Map.of("type", "string"))), List.of("names"),
				false));
		tools.add(tool("set_typer", "Make the named person the current typer.",
				Map.of("name", Map.of("type", "string")), List.of("name"), false));
		tools.add(tool("set_muted", "Mute or unmute the rotate sound.", Map.of("muted", Map.of("type", "boolean")),
				List.of("muted"), false));
		return tools;
	}

	private static Map<String, Object> tool(String name, String description, Map<String, Object> properties,
			List<String> required, boolean readOnly) {
		Map<String, Object> schema = new LinkedHashMap<>();
		schema.put("type", "object");
		schema.put("properties", properties);
		if (!required.isEmpty()) {
			schema.put("required", required);
		}
		Map<String, Object> t = new LinkedHashMap<>();
		t.put("name", name);
		t.put("description", description);
		t.put("inputSchema", schema);
		t.put("annotations", Map.of("readOnlyHint", readOnly, "openWorldHint", false));
		return t;
	}

	private Map<String, Object> callTool(Map<String, Object> params) throws RpcException {
		Object name = params.get("name");
		Map<String, Object> args = asMap(params.get("arguments"));
		Callable<Object> action;
		try {
			action = toolAction(String.valueOf(name), args);
		} catch (IllegalArgumentException e) {
			return toolResult(e.getMessage(), true);
		}
		if (action == null) {
			throw new RpcException(-32602, "Unknown tool: " + name);
		}
		try {
			return toolResult(Json.write(onFxThread(action)), false);
		} catch (IllegalArgumentException e) {
			return toolResult(e.getMessage(), true);
		}
	}

	private Callable<Object> toolAction(String name, Map<String, Object> args) {
		switch (name) {
		case "get_status":
			return timer::status;
		case "start_timer":
			return then(timer::startFromMcp);
		case "pause_timer":
			return then(timer::pauseFromMcp);
		case "stop_timer":
			return then(timer::stopFromMcp);
		case "skip_turn":
			return then(timer::skipFromMcp);
		case "set_turn_length": {
			int minutes = intArg(args, "minutes");
			if (minutes < 1 || minutes > 20) {
				throw new IllegalArgumentException("minutes must be between 1 and 20");
			}
			return then(() -> {
				Settings.instance().setStartTime(minutes);
				Settings.instance().storeTime();
			});
		}
		case "set_rotation": {
			List<String> names = stringListArg(args, "names");
			return then(() -> Settings.instance().replaceUsers(names));
		}
		case "set_typer": {
			String person = stringArg(args, "name");
			return then(() -> Settings.instance().setCurrentUser(person));
		}
		case "set_muted": {
			Object muted = args.get("muted");
			if (!(muted instanceof Boolean b)) {
				throw new IllegalArgumentException("muted must be a boolean");
			}
			return then(() -> timer.setMuted(b));
		}
		default:
			return null;
		}
	}

	/** Runs the action, then reports the resulting status. */
	private Callable<Object> then(Runnable action) {
		return () -> {
			action.run();
			return timer.status();
		};
	}

	private static Object onFxThread(Callable<Object> action) {
		CompletableFuture<Object> future = new CompletableFuture<>();
		Platform.runLater(() -> {
			try {
				future.complete(action.call());
			} catch (Throwable t) {
				future.completeExceptionally(t);
			}
		});
		try {
			return future.get(5, TimeUnit.SECONDS);
		} catch (ExecutionException e) {
			if (e.getCause() instanceof IllegalArgumentException iae) {
				throw iae;
			}
			throw new IllegalStateException(e.getCause());
		} catch (Exception e) {
			throw new IllegalStateException(e);
		}
	}

	private static Map<String, Object> toolResult(String text, boolean isError) {
		Map<String, Object> result = new LinkedHashMap<>();
		result.put("content", List.of(Map.of("type", "text", "text", text)));
		result.put("isError", isError);
		return result;
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> asMap(Object o) {
		return o instanceof Map ? (Map<String, Object>) o : Map.of();
	}

	private static int intArg(Map<String, Object> args, String key) {
		if (args.get(key) instanceof Double d && d == Math.rint(d)) {
			return d.intValue();
		}
		throw new IllegalArgumentException(key + " must be an integer");
	}

	private static String stringArg(Map<String, Object> args, String key) {
		if (args.get(key) instanceof String s && !s.isBlank()) {
			return s.trim();
		}
		throw new IllegalArgumentException(key + " must be a non-empty string");
	}

	private static List<String> stringListArg(Map<String, Object> args, String key) {
		if (!(args.get(key) instanceof List<?> list)) {
			throw new IllegalArgumentException(key + " must be an array of strings");
		}
		List<String> names = new ArrayList<>();
		for (Object o : list) {
			if (!(o instanceof String s) || s.isBlank() || s.contains(",")) {
				throw new IllegalArgumentException(key + " must contain non-empty names without commas");
			}
			names.add(s.trim());
		}
		return names;
	}

	private static final class RpcException extends Exception {
		private static final long serialVersionUID = 1L;
		final int code;

		RpcException(int code, String message) {
			super(message);
			this.code = code;
		}
	}
}
