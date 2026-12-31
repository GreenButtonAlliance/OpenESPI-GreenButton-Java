/*
 * Copyright (c) 2026 Green Button Alliance, Inc.
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 */

package org.greenbuttonalliance.espi.datacustodian.notification;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A receiver on this computer's loopback addresses whose path decides how it answers. It works on plain sockets,
 * because an HTTP server library would not send the broken answers a hostile receiver does (#456).
 */
public final class StubReceiver implements AutoCloseable {

	/** One request as it arrived: the request line's target, the {@code Content-Type} and the body. */
	record Request(String target, String contentType, String body) {
	}

	/** In the body of {@code /error}: must never be shown or logged. */
	public static final String ERROR_BODY = "error-body-of-the-receiver";

	private final List<ServerSocket> listeners = new ArrayList<>();
	private final AtomicInteger connections = new AtomicInteger();
	private final List<Request> requests = new CopyOnWriteArrayList<>();

	public StubReceiver() throws IOException {
		ServerSocket ipv4 = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
		listen(ipv4);
		try {
			listen(new ServerSocket(ipv4.getLocalPort(), 50, InetAddress.getByName("::1")));
		}
		catch (IOException e) {
			// a computer without IPv6: nothing can arrive there
		}
	}

	public int port() {
		return listeners.getFirst().getLocalPort();
	}

	public String url(String path) {
		return "http://127.0.0.1:" + port() + path;
	}

	/** Connections accepted, whether or not a request followed. */
	public int connections() {
		return connections.get();
	}

	List<Request> requests() {
		return requests;
	}

	@Override
	public void close() throws IOException {
		for (ServerSocket listener : listeners) {
			listener.close();
		}
	}

	private void listen(ServerSocket listener) {
		listeners.add(listener);
		Thread.ofVirtual().start(() -> {
			while (!listener.isClosed()) {
				try {
					Socket socket = listener.accept();
					connections.incrementAndGet();
					Thread.ofVirtual().start(() -> serve(socket));
				}
				catch (IOException e) {
					return;
				}
			}
		});
	}

	private void serve(Socket socket) {
		try (socket) {
			InputStream in = new BufferedInputStream(socket.getInputStream());
			String requestLine = readLine(in);
			if (requestLine.isEmpty()) {
				return;
			}
			String contentType = null;
			int length = 0;
			for (String header = readLine(in); !header.isEmpty(); header = readLine(in)) {
				String value = header.substring(header.indexOf(':') + 1).strip();
				if (header.regionMatches(true, 0, "Content-Type:", 0, 13)) {
					contentType = value;
				}
				else if (header.regionMatches(true, 0, "Content-Length:", 0, 15)) {
					length = Integer.parseInt(value);
				}
			}
			String target = requestLine.split(" ")[1];
			requests.add(new Request(target, contentType, new String(in.readNBytes(length), StandardCharsets.UTF_8)));
			answer(target, socket.getOutputStream());
		}
		catch (IOException | InterruptedException e) {
			// the sender dropped the connection, which most of these answers are meant to make it do
		}
	}

	private static void answer(String target, OutputStream out) throws IOException, InterruptedException {
		switch (target) {
			case "/silent" -> Thread.sleep(60_000);
			case "/redirect" -> write(out, "HTTP/1.1 307 X\r\nLocation: /target\r\nContent-Length: 0\r\n\r\n");
			case "/retry" -> write(out, "HTTP/1.1 503 X\r\nRetry-After: 1\r\nContent-Length: 0\r\n\r\n");
			case "/error" -> write(out, "HTTP/1.1 500 X\r\nContent-Length: " + ERROR_BODY.length() + "\r\n\r\n"
					+ ERROR_BODY);
			case "/endless-body", "/endless-error" -> {
				write(out, "HTTP/1.1 " + (target.equals("/endless-body") ? 200 : 500)
						+ " X\r\nTransfer-Encoding: chunked\r\n\r\n");
				while (true) {
					write(out, "1\r\nx\r\n");
					Thread.sleep(100);
				}
			}
			case "/slow-headers" -> {
				write(out, "HTTP/1.1 200 X\r\n");
				while (true) {
					write(out, "X: y\r\n");
					Thread.sleep(200);
				}
			}
			case "/header-flood" -> {
				write(out, "HTTP/1.1 200 X\r\n");
				while (true) {
					write(out, "X: y\r\n");
				}
			}
			case "/long-header" -> {
				write(out, "HTTP/1.1 200 X\r\nX: ");
				while (true) {
					write(out, "y".repeat(1024));
				}
			}
			default -> write(out, "HTTP/1.1 200 X\r\nContent-Length: 0\r\n\r\n");
		}
	}

	private static void write(OutputStream out, String text) throws IOException {
		out.write(text.getBytes(StandardCharsets.US_ASCII));
		out.flush();
	}

	private static String readLine(InputStream in) throws IOException {
		ByteArrayOutputStream line = new ByteArrayOutputStream();
		for (int b = in.read(); b >= 0 && b != '\n'; b = in.read()) {
			if (b != '\r') {
				line.write(b);
			}
		}
		return line.toString(StandardCharsets.US_ASCII);
	}
}
