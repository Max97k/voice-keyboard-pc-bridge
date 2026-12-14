# Copyright 2026 Max97k
# SPDX-License-Identifier: Apache-2.0

import importlib.util
import json
from pathlib import Path
import random
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parent))
import akeyboard_bridge as bridge

MIN_PATH = Path(__file__).resolve().parent / "akeyboard_bridge.min.py"
spec = importlib.util.spec_from_file_location("akeyboard_bridge_min", MIN_PATH)
min_bridge = importlib.util.module_from_spec(spec)
spec.loader.exec_module(min_bridge)

SEED = 20261214
LINE_BREAK_CHARS = ("\r", "\n", "\x0b", "\x0c", "\x85", "\u2028", "\u2029")
TEXT_PIECES = (
    "a", "hello", "中文", "測試", "\U0001F600", "\U0001F680", " ", "\t",
    "\r", "\n", "\r\n", "\x0b", "\x0c", "\x85", "\u2028", "\u2029",
)
UTF16_PIECES = ("a", "z", "你", "好", "\U0001F600", "\U0001F44D", " ", "!")


class FakeStreamSocket:
    def __init__(self, chunks):
        self._chunks = list(chunks)
        self.sent = bytearray()
        self.closed = False

    def recv(self, size):
        if not self._chunks:
            return b""
        return self._chunks.pop(0)

    def sendall(self, data):
        self.sent.extend(data)

    def close(self):
        self.closed = True


class BridgePropertyTests(unittest.TestCase):
    def test_sanitize_unicode_text_parity_and_idempotence(self):
        rng = random.Random(SEED)
        for i in range(500):
            s = "".join(rng.choice(TEXT_PIECES) for _ in range(rng.randint(0, 25)))
            full_clean = bridge.sanitize_unicode_text(s)
            min_clean = min_bridge.cl(s)
            self.assertEqual(full_clean, min_clean, f"seed={SEED} i={i}")
            for lb in LINE_BREAK_CHARS:
                self.assertNotIn(lb, full_clean, f"seed={SEED} i={i}")
            self.assertEqual(full_clean, bridge.sanitize_unicode_text(full_clean), f"seed={SEED} i={i}")

    def test_chunk_utf16_units_parity_surrogates_and_non_positive_guard(self):
        rng = random.Random(SEED + 1)
        for i in range(500):
            s = "".join(rng.choice(UTF16_PIECES) for _ in range(rng.randint(0, 80)))
            max_units = rng.randint(1, 64)
            full_chunks = bridge.chunk_utf16_units(s, max_units=max_units)
            min_chunks = min_bridge.ck(s, max_units)
            self.assertEqual(full_chunks, min_chunks, f"seed={SEED} i={i} m={max_units}")

            rebuilt = bytearray()
            for idx, chunk in enumerate(full_chunks):
                self.assertTrue(len(chunk) >= 1, f"seed={SEED} i={i} empty chunk {idx}")
                if max_units >= 2:
                    self.assertLessEqual(len(chunk), max_units, f"seed={SEED} i={i} chunk too big")
                else:
                    self.assertLessEqual(len(chunk), 2, f"seed={SEED} i={i} single-surrogate chunk")
                self.assertFalse(0xDC00 <= chunk[0] <= 0xDFFF, f"seed={SEED} i={i} leading low surrogate")
                self.assertFalse(0xD800 <= chunk[-1] <= 0xDBFF, f"seed={SEED} i={i} trailing high surrogate")
                for unit in chunk:
                    rebuilt.extend(unit.to_bytes(2, "little"))

            self.assertEqual(rebuilt.decode("utf-16-le"), s, f"seed={SEED} i={i}")

        for bad in (0, -1, -32):
            with self.assertRaises(ValueError):
                bridge.chunk_utf16_units("abc", max_units=bad)
            with self.assertRaises(ValueError):
                min_bridge.ck("abc", bad)

    def test_process_line_parity_and_focus_call_order(self):
        rng = random.Random(SEED + 2)
        payloads = [
            lambda: json.dumps({"type": "text", "value": "".join(rng.choice(TEXT_PIECES) for _ in range(rng.randint(0, 12)))}),
            lambda: json.dumps({"type": "key", "key": rng.choice(["ENTER", "BACKSPACE", "TAB", 123, None])}),
            lambda: json.dumps({"type": rng.choice(["unknown", "", None]), "value": "x"}),
            lambda: json.dumps({"type": "text", "value": rng.choice([123, None, ["a"]])}),
            lambda: rng.choice(["not-json", "[]", "123", '"str"', "   ", ""]),
        ]

        for i in range(500):
            line = rng.choice(payloads)()
            has_focus = rng.choice([True, False])
            send_mode = rng.choice(["ok", "uipi", "partial"])

            full_focus_calls = 0
            min_focus_calls = 0

            def full_ff():
                nonlocal full_focus_calls
                full_focus_calls += 1
                return has_focus

            def min_ff():
                nonlocal min_focus_calls
                min_focus_calls += 1
                return has_focus

            def full_sf(inputs):
                if send_mode == "ok":
                    return len(inputs)
                if send_mode == "uipi":
                    return 0
                return max(0, len(inputs) - 1) if len(inputs) > 1 else 1

            def min_sf(n, arr, sz):
                if send_mode == "ok":
                    return n
                if send_mode == "uipi":
                    return 0
                return max(0, n - 1) if n > 1 else 1

            res_full = bridge.process_line(line, send_input_fn=full_sf, has_focus_fn=full_ff, map_vk_fn=lambda k: 0x1C)
            res_min = min_bridge.pr(line, sf=min_sf, ff=min_ff, mf=lambda k, fl: 0x1C)
            self.assertEqual(res_full, res_min, f"seed={SEED} i={i} line={line!r}")
            self.assertEqual(full_focus_calls, min_focus_calls, f"seed={SEED} i={i} line={line!r}")

    def test_handle_client_data_chunk_boundary_invariance_and_oversize_guard(self):
        rng = random.Random(SEED + 3)

        def run_stream(chunks, use_min):
            sock = FakeStreamSocket(chunks)
            buf = bytearray()
            fn = min_bridge.hc if use_min else bridge._handle_client_data
            pf = (lambda line: min_bridge.pr(line, sf=lambda n, a, s: n, ff=lambda: True, mf=lambda k, f: 0x1C)) if use_min else (lambda line: bridge.process_line(line, send_input_fn=lambda inp: len(inp), has_focus_fn=lambda: True, map_vk_fn=lambda k: 0x1C))
            while fn(sock, buf, pf):
                if not sock._chunks:
                    break
            return bytes(sock.sent), sock.closed, bytes(buf)

        for i in range(200):
            msgs = []
            for _ in range(rng.randint(1, 6)):
                kind = rng.randint(0, 3)
                if kind == 0:
                    msgs.append((json.dumps({"type": "text", "value": "測試" * rng.randint(1, 5)}) + "\n").encode("utf-8"))
                elif kind == 1:
                    msgs.append((json.dumps({"type": "key", "key": "ENTER"}) + "\n").encode("utf-8"))
                elif kind == 2:
                    msgs.append(b"\xff\xfe\n")
                else:
                    msgs.append(b"bad-json\n")
            stream = b"".join(msgs)

            splits = []
            pos = 0
            while pos < len(stream):
                step = rng.randint(1, 32)
                splits.append(stream[pos:pos + step])
                pos += step

            sent_whole, _, _ = run_stream([stream], use_min=False)
            sent_split_full, _, buf_full = run_stream(splits, use_min=False)
            sent_split_min, _, buf_min = run_stream(splits, use_min=True)

            self.assertEqual(sent_whole, sent_split_full, f"seed={SEED} i={i}")
            self.assertEqual(sent_split_full, sent_split_min, f"seed={SEED} i={i}")
            self.assertEqual(buf_full, b"", f"seed={SEED} i={i}")
            self.assertEqual(buf_min, b"", f"seed={SEED} i={i}")

        for i in range(20):
            total_len = rng.randint(bridge.MAX_LINE_BYTES + 1, bridge.MAX_LINE_BYTES + 2048)
            payload = b"a" * total_len
            splits = [payload[j:j + 1024] for j in range(0, len(payload), 1024)]

            for use_min in (False, True):
                sock = FakeStreamSocket(splits)
                buf = bytearray()
                fn = min_bridge.hc if use_min else bridge._handle_client_data
                keep = True
                while keep and sock._chunks:
                    keep = fn(sock, buf)
                self.assertFalse(keep, f"seed={SEED} i={i} use_min={use_min}")
                self.assertTrue(sock.closed, f"seed={SEED} i={i} use_min={use_min}")
                self.assertEqual(bytes(sock.sent), b'{"ok":false,"err":"line_too_long"}\n')
                self.assertEqual(len(buf), 0)


if __name__ == "__main__":
    unittest.main()
