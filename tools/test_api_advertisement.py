from pathlib import Path
import tempfile
import unittest
from prepare_api2 import link_suite_sdk, remove_sdk_link
from verify_api2_assets import LYRICS_SDK_ROUTES, validate_api_advertisement, validate_lyrics_sdk


class ApiAdvertisementTests(unittest.TestCase):
    def test_repeated_preparation_preserves_sdk_runtime_relationship(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            source = root / "assets/nodejs-src"
            source.mkdir(parents=True)
            runtime = source.parent / "nodejs"
            runtime.mkdir()
            marker = source / "package.json"
            marker.write_text("{}")
            link = root / "suite/node_modules/spotifyplus"
            for _ in range(2):
                link_suite_sdk(link, source)
                self.assertEqual((link.resolve().parent / "nodejs").resolve(), runtime.resolve())
            remove_sdk_link(link)
            self.assertTrue(marker.is_file())

    def test_packaged_loader_and_public_api_must_agree(self):
        sdk = b'version: script_manifest_1.CURRENT_SCRIPT_API,'
        manifest = b'exports.CURRENT_SCRIPT_API = 2;'
        validate_api_advertisement(sdk, manifest)
        with self.assertRaisesRegex(AssertionError, 'loader constant'):
            validate_api_advertisement(b'version: 1,', manifest)
        with self.assertRaisesRegex(AssertionError, 'support API 2'):
            validate_api_advertisement(sdk, b'exports.CURRENT_SCRIPT_API = 1;')

    def test_packaged_lyrics_sdk_must_expose_native_routes_and_refresh_event(self):
        sdk = b"\n".join(name + b": () => request('" + route + b"'),"
                         for name, route in LYRICS_SDK_ROUTES.items())
        events = b"const spotifyEvents = new Set(['lyrics.providerChanged', 'lyrics.offsetChanged']);"
        validate_lyrics_sdk(sdk, events)
        with self.assertRaisesRegex(AssertionError, 'cancelWordTiming'):
            validate_lyrics_sdk(sdk.replace(b'lyrics.cancelTiming', b'other'), events)
        with self.assertRaisesRegex(AssertionError, 'offset event'):
            validate_lyrics_sdk(sdk, events.replace(b'lyrics.offsetChanged', b'other'))
        with self.assertRaisesRegex(AssertionError, 'lookupWordTiming'):
            validate_lyrics_sdk(sdk.replace(b'lookupWordTiming:', b'legacyWordTiming:'), events)
        with self.assertRaisesRegex(AssertionError, 'provider refresh event'):
            validate_lyrics_sdk(sdk, b'')
