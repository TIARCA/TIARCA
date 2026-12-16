#!/usr/bin/env python3
"""Deterministic, loopback-only IRC workload for on-device CPU comparisons."""
import argparse
import select
import socket
import threading
import time

HOST = "127.0.0.1"
SERVER = "fixture.local"
CHANNEL = "#bench"
USERS = tuple(f"bench{i:02d}" for i in range(8))


def mask(nick):
    return f"{nick}!ident{nick[-2:]}@fixture-{nick[-2:]}.invalid"


def event(index):
    """One fixed wire event per index; no personal data or random values."""
    kind = index % 16
    nick = USERS[index % len(USERS)]
    if kind == 14:
        return f":{mask(USERS[-1])} PART {CHANNEL} :fixture cycle"
    if kind == 15:
        return f":{mask(USERS[-1])} JOIN {CHANNEL}"
    if kind == 12:
        return f":{mask(nick)} NOTICE {CHANNEL} :fixture notice {index:06d}"
    if kind == 13:
        return f":{mask(nick)} PRIVMSG {CHANNEL} :\x01ACTION fixture action {index:06d}\x01"
    return f":{mask(nick)} PRIVMSG {CHANNEL} :fixture message {index:06d} hello bench00"


def parse_command(line):
    # IRC permits a trailing parameter prefixed with ':' even when it contains
    # only one word, e.g. TIARCA's JOIN :#bench and CAP :END.
    head, separator, trailing = line.partition(" :")
    parts = head.split()
    if not parts:
        return "", []
    return parts[0].upper(), parts[1:] + ([trailing] if separator else [])


def serve_connection(sock, rate, count, delay, report=print, start_gate=None):
    nick = "testclient"
    got_nick = got_user = registered = cap = joined = False
    pending = b""
    start = None
    emitted = 0
    sock.settimeout(5)

    def send(line):
        sock.sendall((line + "\r\n").encode("utf-8"))

    def numeric(code, params):
        send(f":{SERVER} {code} {nick} {params}")

    def names():
        numeric("353", f"= {CHANNEL} :{nick} " + " ".join(USERS))
        numeric("366", f"{CHANNEL} :End of NAMES")

    def welcome():
        numeric("001", f":Welcome {nick}")
        numeric("005", "CHANTYPES=# PREFIX=(ov)@+ CASEMAPPING=rfc1459 CHANMODES=b,k,l,imnpst :supported")
        numeric("376", ":End of MOTD")

    while True:
        now = time.monotonic()
        if joined and start is None and (start_gate is None or start_gate.is_set()):
            start = now + delay
        due = None if start is None or emitted >= count else start + emitted / rate
        if due is not None and now >= due:
            if emitted == 0:
                report(f"START rate={rate}/s events={count}")
            send(event(emitted))
            emitted += 1
            if emitted == count:
                report(f"COMPLETE emitted={emitted}/{count}")
            continue
        wait = 0.25 if due is None else min(0.25, max(0, due - now))
        ready, _, _ = select.select([sock], [], [], wait)
        if not ready:
            continue
        data = sock.recv(4096)
        if not data:
            break
        pending += data
        if len(pending) > 65536:
            raise ValueError("Oversized client input")
        while b"\n" in pending:
            raw, pending = pending.split(b"\n", 1)
            line = raw.rstrip(b"\r").decode("utf-8", errors="replace")
            command, args = parse_command(line)
            if start_gate is not None and not start_gate.is_set():
                # Only protocol verbs from the synthetic client, never arguments or credentials.
                report("CLIENT " + (command if command in {"CAP", "NICK", "USER", "PING",
                       "JOIN", "NAMES", "MODE", "WHO", "WHOIS", "QUIT", "PONG", "AWAY"} else "OTHER"))
            if command == "CAP" and args:
                if args[0].upper() == "LS":
                    cap = True
                    send(f":{SERVER} CAP * LS :")
                elif args[0].upper() == "REQ":
                    send(f":{SERVER} CAP {nick} NAK :" + " ".join(args[1:]).lstrip(":"))
                elif args[0].upper() == "END":
                    cap = False
            elif command == "NICK" and args:
                nick = args[0].lstrip(":")
                got_nick = True
            elif command == "USER":
                got_user = True
            elif command == "PING":
                send(f":{SERVER} PONG {SERVER} :" + " ".join(args).lstrip(":"))
            elif command == "QUIT":
                return emitted
            elif registered and command == "JOIN" and args and CHANNEL in args[0].split(","):
                if not joined:
                    joined = True
                    send(f":{nick}!client@localhost JOIN {CHANNEL}")
                    numeric("331", f"{CHANNEL} :No topic")
                    names()
                    if start_gate is None:
                        start = time.monotonic() + delay
                    report(f"JOIN {CHANNEL}; workload starts in {delay}s" if start_gate is None
                           else f"JOIN {CHANNEL}; waiting for benchmark gate")
            elif registered and command == "NAMES":
                names()
            elif registered and command == "MODE" and args and args[0] == CHANNEL:
                if len(args) == 1:
                    numeric("324", f"{CHANNEL} +nt")
                elif args[1] == "+b" or args[1] == "b":
                    numeric("368", f"{CHANNEL} :End of ban list")
            elif registered and command == "WHO":
                target = args[0] if args else CHANNEL
                if target == CHANNEL:
                    for user in USERS:
                        ident, host = mask(user).split("!", 1)[1].split("@", 1)
                        numeric("352", f"{CHANNEL} {ident} {host} {SERVER} {user} H :0 Fixture user")
                numeric("315", f"{target} :End of WHO")
            elif registered and command == "WHOIS" and args:
                target = args[-1]
                if target in USERS:
                    ident, host = mask(target).split("!", 1)[1].split("@", 1)
                    numeric("311", f"{target} {ident} {host} * :Fixture user")
                    numeric("318", f"{target} :End of WHOIS")
                else:
                    numeric("401", f"{target} :No such nick")
            # Never log client commands, credentials or message contents. Outgoing
            # moderation is deliberately not applied to the deterministic fixture.
            if got_nick and got_user and not cap and not registered:
                registered = True
                welcome()
                if start_gate is not None:
                    report("REGISTERED")
    return emitted


def check_wire(join_command, gated):
    server, client = socket.socketpair()
    gate = threading.Event() if gated else None
    joined = threading.Event()

    def report(line):
        if line.startswith("JOIN "):
            joined.set()
    result = []
    errors = []

    def worker():
        try:
            with server:
                result.append(serve_connection(server, 1000, 16, 0, report, gate))
        except Exception as error:
            errors.append(error)

    thread = threading.Thread(target=worker)
    thread.start()
    try:
        with client:
            client.settimeout(3)
            client.sendall(b"CAP LS 302\r\nNICK test\r\nUSER test 0 * :test\r\nCAP END\r\n" + join_command + b"\r\n")
            assert joined.wait(2), "Fixture did not accept JOIN"
            if gate is not None:
                # The fixture must not send workload events until the host is ready.
                before = b""
                while select.select([client], [], [], 0.1)[0]:
                    before += client.recv(4096)
                assert b" 366 test #bench " in before
                assert not any((event(i) + "\r\n").encode() in before for i in range(16))
                gate.set()
            else:
                before = b""
            expected = [(event(i) + "\r\n").encode() for i in range(16)]
            wire = before
            while expected[-1] not in wire:
                chunk = client.recv(4096)
                if not chunk:
                    raise AssertionError("Fixture closed early")
                wire += chunk
            assert b" 001 test " in wire and b" 366 test #bench " in wire
            actual = [line + b"\r\n" for line in wire.split(b"\r\n") if line.startswith(b":bench")]
            assert actual == expected, actual
            client.sendall(b"QUIT :done\r\n")
    finally:
        thread.join(6)
    assert not thread.is_alive() and not errors and result == [16], (errors, result)
    print("Fixture wire check passed:", join_command.decode(), "gated=", gated)


def self_test():
    assert parse_command("JOIN :#bench") == ("JOIN", ["#bench"])
    assert parse_command("JOIN #bench") == ("JOIN", ["#bench"])
    assert parse_command("CAP :END") == ("CAP", ["END"])
    assert parse_command("WHO :#bench") == ("WHO", ["#bench"])
    assert parse_command("USER test 0 * :Fixture client") == ("USER", ["test", "0", "*", "Fixture client"])
    assert parse_command("PING :a b") == ("PING", ["a b"])
    assert parse_command(" ") == ("", [])
    check_wire(b"JOIN #bench", False)
    check_wire(b"JOIN :#bench", True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=16667)
    parser.add_argument("--rate", type=int, default=4)
    parser.add_argument("--events", type=int, default=480)
    parser.add_argument("--start-delay", type=int, default=15)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    if not (1024 <= args.port <= 65535 and 1 <= args.rate <= 100 and 1 <= args.events <= 100000 and 0 <= args.start_delay <= 120):
        parser.error("Invalid port, rate, event count or start delay")
    with socket.socket() as listener:
        listener.bind((HOST, args.port))
        listener.listen(1)
        print(f"Listening on {HOST}:{args.port}; join {CHANNEL}", flush=True)
        client, _ = listener.accept()
        with client:
            emitted = serve_connection(client, args.rate, args.events, args.start_delay,
                                       lambda message: print(message, flush=True))
        if emitted != args.events:
            raise SystemExit(f"INCOMPLETE emitted={emitted}/{args.events}")


if __name__ == "__main__":
    main()
