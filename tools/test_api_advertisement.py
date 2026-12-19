import unittest
from verify_api2_assets import LYRICS_SDK_ROUTES, validate_api_advertisement, validate_lyrics_sdk


class ApiAdvertisementTests(unittest.TestCase):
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
        events = b"const spotifyEvents = new Set(['lyrics.providerChanged']);"
        validate_lyrics_sdk(sdk, events)
        with self.assertRaisesRegex(AssertionError, 'lookupWordTiming'):
            validate_lyrics_sdk(sdk.replace(b'lookupWordTiming:', b'legacyWordTiming:'), events)
        with self.assertRaisesRegex(AssertionError, 'provider refresh event'):
            validate_lyrics_sdk(sdk, b'')
