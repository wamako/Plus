"""Process-local network policy for the offline test runner and JVM bridge."""
import ipaddress
import sys
import unittest


def allowed(host):
    if host == "localhost":
        return True
    try:
        return ipaddress.ip_address(host).is_loopback
    except ValueError:
        return False


def install():
    violations = []

    def audit(event, args):
        if event in {"socket.connect", "socket.bind", "socket.sendto", "socket.getnameinfo"}:
            address = args[-1] if event != "socket.getnameinfo" else args[0]
            host = address[0] if isinstance(address, tuple) else None
        elif event in {"socket.getaddrinfo", "socket.gethostbyname", "socket.gethostbyaddr"}:
            host = args[0]
        else:
            return
        if not allowed(host):
            violations.append(event)
            raise PermissionError("Non-loopback network attempt during offline tests")

    sys.addaudithook(audit)
    return violations


if __name__ == "__main__":
    violations = install()
    suite = unittest.defaultTestLoader.discover("tests")
    result = unittest.TextTestRunner(verbosity=2).run(suite)
    if violations:
        sys.exit("Network policy violated")
    sys.exit(0 if result.wasSuccessful() and result.testsRun and not result.skipped else 1)
