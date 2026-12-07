package com.greatwebguy.application;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Minimal JSON reader/writer: objects are Maps, arrays are Lists, numbers are Doubles. */
final class Json {
	private final String s;
	private int i;

	private Json(String s) {
		this.s = s;
	}

	static Object parse(String text) {
		Json p = new Json(text);
		p.ws();
		Object v = p.value();
		p.ws();
		if (p.i != p.s.length()) {
			throw p.error("Unexpected trailing characters");
		}
		return v;
	}

	private IllegalArgumentException error(String msg) {
		return new IllegalArgumentException(msg + " at position " + i);
	}

	private void ws() {
		while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
			i++;
		}
	}

	private char peek() {
		if (i >= s.length()) {
			throw error("Unexpected end of input");
		}
		return s.charAt(i);
	}

	private void expect(char c) {
		if (peek() != c) {
			throw error("Expected '" + c + "'");
		}
		i++;
	}

	private Object value() {
		char c = peek();
		switch (c) {
		case '{':
			return object();
		case '[':
			return array();
		case '"':
			return string();
		case 't':
			return literal("true", Boolean.TRUE);
		case 'f':
			return literal("false", Boolean.FALSE);
		case 'n':
			return literal("null", null);
		default:
			if (c == '-' || (c >= '0' && c <= '9')) {
				return number();
			}
			throw error("Unexpected character '" + c + "'");
		}
	}

	private Object literal(String word, Object v) {
		if (!s.startsWith(word, i)) {
			throw error("Expected " + word);
		}
		i += word.length();
		return v;
	}

	private Map<String, Object> object() {
		Map<String, Object> m = new LinkedHashMap<>();
		expect('{');
		ws();
		if (peek() == '}') {
			i++;
			return m;
		}
		while (true) {
			ws();
			String k = string();
			ws();
			expect(':');
			ws();
			m.put(k, value());
			ws();
			if (peek() == ',') {
				i++;
				continue;
			}
			expect('}');
			return m;
		}
	}

	private List<Object> array() {
		List<Object> l = new ArrayList<>();
		expect('[');
		ws();
		if (peek() == ']') {
			i++;
			return l;
		}
		while (true) {
			ws();
			l.add(value());
			ws();
			if (peek() == ',') {
				i++;
				continue;
			}
			expect(']');
			return l;
		}
	}

	private String string() {
		expect('"');
		StringBuilder b = new StringBuilder();
		while (true) {
			char c = peek();
			i++;
			if (c == '"') {
				return b.toString();
			}
			if (c != '\\') {
				b.append(c);
				continue;
			}
			char e = peek();
			i++;
			switch (e) {
			case '"': b.append('"'); break;
			case '\\': b.append('\\'); break;
			case '/': b.append('/'); break;
			case 'b': b.append('\b'); break;
			case 'f': b.append('\f'); break;
			case 'n': b.append('\n'); break;
			case 'r': b.append('\r'); break;
			case 't': b.append('\t'); break;
			case 'u':
				if (i + 4 > s.length()) {
					throw error("Bad unicode escape");
				}
				b.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
				i += 4;
				break;
			default:
				throw error("Bad escape");
			}
		}
	}

	private Double number() {
		int start = i;
		while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
			i++;
		}
		try {
			return Double.valueOf(s.substring(start, i));
		} catch (NumberFormatException e) {
			throw error("Bad number");
		}
	}

	static String write(Object v) {
		StringBuilder b = new StringBuilder();
		write(v, b);
		return b.toString();
	}

	private static void write(Object v, StringBuilder b) {
		if (v == null) {
			b.append("null");
		} else if (v instanceof String str) {
			quote(str, b);
		} else if (v instanceof Double d && d == Math.rint(d) && !d.isInfinite()) {
			b.append(d.longValue());
		} else if (v instanceof Number || v instanceof Boolean) {
			b.append(v);
		} else if (v instanceof Map<?, ?> m) {
			b.append('{');
			boolean first = true;
			for (Map.Entry<?, ?> e : m.entrySet()) {
				if (!first) {
					b.append(',');
				}
				first = false;
				quote(String.valueOf(e.getKey()), b);
				b.append(':');
				write(e.getValue(), b);
			}
			b.append('}');
		} else if (v instanceof Iterable<?> l) {
			b.append('[');
			boolean first = true;
			for (Object o : l) {
				if (!first) {
					b.append(',');
				}
				first = false;
				write(o, b);
			}
			b.append(']');
		} else {
			quote(v.toString(), b);
		}
	}

	private static void quote(String str, StringBuilder b) {
		b.append('"');
		for (int k = 0; k < str.length(); k++) {
			char c = str.charAt(k);
			switch (c) {
			case '"': b.append("\\\""); break;
			case '\\': b.append("\\\\"); break;
			case '\n': b.append("\\n"); break;
			case '\r': b.append("\\r"); break;
			case '\t': b.append("\\t"); break;
			default:
				if (c < 0x20) {
					b.append(String.format("\\u%04x", (int) c));
				} else {
					b.append(c);
				}
			}
		}
		b.append('"');
	}
}
