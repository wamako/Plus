from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "src"))

from plus_lyrics.formats import FormatValidationError, validate_auxiliary_lrc, validate_lyrics_content


class FormatAndTranslationTests(unittest.TestCase):
    def test_supported_formats_preserve_actual_precision(self) -> None:
        self.assertEqual("line", validate_lyrics_content("lrc", "[00:01.00]Line one\n[00:04.00]Line two", 60_000))
        self.assertEqual("word", validate_lyrics_content("eslrc", "[00:01.00]Word [00:01.50]two[00:03.00]", 60_000))
        self.assertEqual("line", validate_lyrics_content("eslrc", "[00:01.00]Line only in eslrc", 60_000))
        self.assertEqual("word", validate_lyrics_content("yrc", "[1000,2000](1000,500,0)Hi (1500,500,0)there", 60_000))
        self.assertEqual(
            "line",
            validate_lyrics_content("richsync", '[{"ts":1.0,"te":3.0,"l":[{"c":"Hi","o":0.0}],"x":"Hi"}]', 60_000),
        )
        self.assertEqual(
            "word",
            validate_lyrics_content(
                "ttml",
                '<tt xmlns="http://www.w3.org/ns/ttml"><body><div><p begin="00:01.000" end="00:03.000"><span begin="00:01.000" end="00:02.000">Hi</span></p></div></body></tt>',
                60_000,
            ),
        )
        self.assertEqual("plain", validate_lyrics_content("plain", "Plain line one\nPlain line two", 60_000))

    def test_rejects_xml_entities_and_malformed_timestamps(self) -> None:
        with self.assertRaises(FormatValidationError):
            validate_lyrics_content("ttml", '<!DOCTYPE tt [<!ENTITY xxe "bad">]><tt/>', 60_000)

        with self.assertRaises(FormatValidationError):
            validate_lyrics_content("lrc", "[05:00.00]Past duration", 60_000)

        with self.assertRaises(FormatValidationError):
            validate_lyrics_content("richsync", '[{"ts":4.0,"te":2.0,"x":"backwards"}]', 60_000)

        with self.assertRaises(FormatValidationError):
            validate_lyrics_content("yrc", "[1000,2000](500,500,0)Before line start", 60_000)

    def test_auxiliary_lrc_pairing_validation(self) -> None:
        base = "[00:01.00]Line one\n[00:04.00]Line two"
        good_trans = "[00:01.00]Linea uno\n[00:04.00]Linea dos"
        bad_count = "[00:01.00]Linea uno"
        bad_time = "[00:01.00]Linea uno\n[00:09.00]Linea dos"

        self.assertTrue(validate_auxiliary_lrc("lrc", base, good_trans, 60_000))
        self.assertFalse(validate_auxiliary_lrc("lrc", base, bad_count, 60_000))
        self.assertFalse(validate_auxiliary_lrc("lrc", base, bad_time, 60_000))


if __name__ == "__main__":
    unittest.main()
