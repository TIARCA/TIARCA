#!/usr/bin/env python3
"""Deterministic loopback-only IRC workload; no real messages or identities."""
import argparse
from collections import Counter
from dataclasses import dataclass, replace
import hashlib
import json
import random
import select
import socket
import threading
import time

HOST = "127.0.0.1"
SERVER = "fixture.local"
CHANNELS = ("#bench", "#bench2", "#bench3")
CHANNEL = CHANNELS[0]
CLIENT = "testclient"
SHARED = tuple(f"shared{i:03d}" for i in range(150))
PROFILES = {
    "normal": (("normal", 4, 120),),
    "peaks": (("intense", 7, 420), ("sustained", 13, 780),
              ("short-burst", 50, 500), ("mass-quit", 150, 150)),
}


def mask(nick):
    # Alternate nicknames retain the same synthetic connection evidence.
    identity = nick.removesuffix("x")
    return f"{nick}!id{identity}@{identity}.invalid"


@dataclass(frozen=True)
class Event:
    phase: str
    due: float
    line: str
    channels: tuple
    message: int = -1


class Workload:
    """Precompute the wire trace and independent expectations for all channels."""
    def __init__(self, phases):
        self.phases = phases
        self.initial = {ch: set(SHARED) | {f"talk{c}{i:02d}" for i in range(8)}
                        for c, ch in enumerate(CHANNELS)}
        roster = {ch: set(users) for ch, users in self.initial.items()}
        talkers = [[f"talk{c}{i:02d}" for i in range(8)] for c in range(len(CHANNELS))]
        self.events = []
        # Per 100 channel events: 32 JOIN, 29 QUIT, 2 PART, 1 KICK,
        # 26 chat messages, 8 MODE and 2 NICK (IRCv3 events not replayed).
        # Shuffle units, preserving each membership cycle.
        units = [("JOIN", "QUIT")] * 29 + [("JOIN", "PART")] * 2 + [("JOIN", "KICK")]
        units += [("MSG",)] * 26 + [("MODE",)] * 8 + [("NICK",)] * 2
        queues = [[] for _ in CHANNELS]
        churn = [0] * len(CHANNELS)
        pending = [None] * len(CHANNELS)
        message_count = [0] * len(CHANNELS)
        voiced = set()
        randomizer = random.Random(346)
        offset = 0.0
        for phase, rate, count in phases:
            for i in range(count):
                number = len(self.events)
                if phase == "mass-quit":
                    nick = SHARED[i]
                    channels = tuple(ch for ch in CHANNELS if nick in roster[ch])
                    assert channels == CHANNELS
                    for ch in channels:
                        roster[ch].remove(nick)
                    line = f":{mask(nick)} QUIT :fixture network split"
                    msg = -1
                else:
                    c = number % len(CHANNELS)
                    ch = CHANNELS[c]
                    channels = (ch,)
                    if not queues[c]:
                        block = units.copy()
                        randomizer.shuffle(block)
                        queues[c] = [kind for unit in block for kind in unit]
                    kind = queues[c].pop(0)
                    nick = talkers[c][i % len(talkers[c])]
                    msg = -1
                    if kind == "JOIN":
                        nick = f"churn{c}{churn[c] % 24:02d}"
                        churn[c] += 1
                        assert nick not in roster[ch] and pending[c] is None
                        pending[c] = nick
                        roster[ch].add(nick)
                        line = f":{mask(nick)} JOIN {ch}"
                    elif kind in ("QUIT", "PART", "KICK"):
                        nick = pending[c]
                        assert nick in roster[ch]
                        roster[ch].remove(nick)
                        pending[c] = None
                        if kind == "QUIT":
                            line = f":{mask(nick)} QUIT :fixture churn"
                        elif kind == "PART":
                            line = f":{mask(nick)} PART {ch} :fixture churn"
                        else:
                            line = f":{SERVER} KICK {ch} {nick} :fixture churn"
                    elif kind == "MODE":
                        mode = "-v" if nick in voiced else "+v"
                        voiced.symmetric_difference_update({nick})
                        line = f":{SERVER} MODE {ch} {mode} {nick}"
                    elif kind == "NICK":
                        new = nick.removesuffix("x") if nick.endswith("x") else nick + "x"
                        roster[ch].remove(nick)
                        roster[ch].add(new)
                        talkers[c][talkers[c].index(nick)] = new
                        if nick in voiced:
                            voiced.remove(nick)
                            voiced.add(new)
                        line = f":{mask(nick)} NICK :{new}"
                    else:
                        msg = number
                        m = message_count[c]
                        message_count[c] += 1
                        if m % 16 == 12:
                            line = f":{mask(nick)} NOTICE {ch} :fixture notice {msg:06d}"
                        elif m % 16 == 13:
                            line = f":{mask(nick)} PRIVMSG {ch} :\x01ACTION fixture action {msg:06d}\x01"
                        else:
                            # Synthetic varying text lengths; no journal text.
                            tail = ("hello", "good evening everyone", "a short synthetic conversation "
                                    "about the ordinary daily IRC activity", "synthetic " * 20)[m % 4]
                            line = f":{mask(nick)} PRIVMSG {ch} :fixture message {msg:06d} {tail.rstrip()}"
                self.events.append(Event(phase, offset + i / rate, line, channels, msg))
            offset += count / rate
        self.duration = offset
        self.final = roster
        self.digest = hashlib.sha256("\n".join(e.line for e in self.events).encode()).hexdigest()

    def manifest(self):
        return {
            "messages": {ch: [e.message for e in self.events if ch in e.channels and e.message >= 0]
                         for ch in CHANNELS},
            "initial": {ch: sorted(users | {CLIENT}) for ch, users in self.initial.items()},
            "final": {ch: sorted(users | {CLIENT}) for ch, users in self.final.items()},
        }

    def summary(self):
        result = []
        for phase, rate, count in self.phases:
            events = [e for e in self.events if e.phase == phase]
            wire = Counter(e.line.split()[1] for e in events)
            channel = Counter(ch for e in events for ch in e.channels)
            result.append(dict(phase=phase, wire_rate=rate, duration_s=count / rate,
                               wire_events=count, channel_events=sum(channel.values()),
                               per_channel=dict(channel), wire_verbs=dict(wire)))
        return result


class AutoModV2Workload(Workload):
    """Synthetic messages for one moderated channel; rates are per phase, not a replay."""
    WINDOWS = (("normal",30,60), ("hour2x",86,60), ("burst1",16,1), ("burst5",40,5),
               ("burst10",62,10), ("burst30",150,30),
               ("minute",192,60), ("sustained",694,300))

    def __init__(self, selected=None):
        # Isolated windows let the queue recover between independent scenarios.
        windows=tuple(w for w in self.WINDOWS if selected is None or w[0]==selected)
        if not windows:raise ValueError("Unknown AutoMod v2 phase")
        self.phases=tuple((name,count/duration,count) for name,count,duration in windows)
        self.initial={ch:set(SHARED)|{f"talk{c}{i:02d}" for i in range(8)}
                      for c,ch in enumerate(CHANNELS)}
        self.final={ch:set(users) for ch,users in self.initial.items()}
        self.events=[]
        offset=0.0
        for phase,rate,count in self.phases:
            for i in range(count):
                number=len(self.events)
                nick=f"talk0{i%8:02d}"
                line=f":{mask(nick)} PRIVMSG {CHANNEL} :fixture message {number:06d} ordinary synthetic conversation"
                self.events.append(Event(phase,offset+i/rate,line,(CHANNEL,),number))
            offset+=count/rate
        self.duration=offset
        self.digest=hashlib.sha256("\n".join(e.line for e in self.events).encode()).hexdigest()


def workload(profile="normal", rate=None, count=None):
    if rate is None and count is None:
        return Workload(PROFILES[profile])
    if profile != "normal" or rate is None or count is None:
        raise ValueError("Custom rate and count must be supplied together, for normal only")
    if not 1 <= rate <= 100 or not 16 <= count <= 10000 or count / rate > 480:
        raise ValueError("Custom workload: 1–100 events/s, 16–10000 events, at most 480 s")
    return Workload((("custom", rate, count),))


def parse_command(line):
    head, separator, trailing = line.partition(" :")
    parts = head.split()
    if not parts:
        return "", []
    return parts[0].upper(), parts[1:] + ([trailing] if separator else [])


def serve_connection(sock, trace, delay, report=print, start_gate=None, on_send=None):
    nick = CLIENT
    got_nick = got_user = registered = cap = False
    joined = set()
    roster = {ch: set(users) for ch, users in trace.initial.items()}
    voiced = set()
    pending = b""
    start = None
    emitted = 0
    sock.settimeout(5)

    def send(line):
        data = (line + "\r\n").encode("utf-8")
        assert len(data) <= 512, line
        sock.sendall(data)

    def numeric(code, params):
        send(f":{SERVER} {code} {nick} {params}")

    def names(ch):
        users = [nick, *[("+" if user in voiced else "") + user for user in sorted(roster[ch])]]
        # Stay well within the 512-byte IRC line limit.
        for i in range(0, len(users), 20):
            numeric("353", f"= {ch} :" + " ".join(users[i:i+20]))
        numeric("366", f"{ch} :End of NAMES")

    def apply(e):
        sender, verb, *params = e.line.split()
        user = sender[1:].split("!", 1)[0]
        if verb == "JOIN":
            roster[params[0]].add(user)
        elif verb in ("QUIT", "PART"):
            for ch in e.channels:
                roster[ch].remove(user)
        elif verb == "KICK":
            roster[params[0]].remove(params[1])
        elif verb == "NICK":
            for ch in e.channels:
                roster[ch].remove(user)
                roster[ch].add(params[0].lstrip(":"))
            if user in voiced:
                voiced.remove(user)
                voiced.add(params[0].lstrip(":"))
        elif verb == "MODE":
            voiced.symmetric_difference_update({params[2]})

    while True:
        now = time.monotonic()
        if joined == set(CHANNELS) and start is None and (start_gate is None or start_gate.is_set()):
            start = now + delay
        e = trace.events[emitted] if start is not None and emitted < len(trace.events) else None
        due = None if e is None else start + e.due
        if due is not None and now >= due:
            if emitted == 0:
                report(f"START events={len(trace.events)} duration={trace.duration:.3f}s")
            if emitted == 0 or e.phase != trace.events[emitted-1].phase:
                report(f"PHASE {e.phase} start elapsed={now-start:.3f}s")
            if on_send is not None and e.message>=0:on_send(e.message,time.monotonic())
            send(e.line)
            apply(e)
            emitted += 1
            if emitted == len(trace.events) or e.phase != trace.events[emitted].phase:
                report(f"PHASE {e.phase} end elapsed={time.monotonic()-start:.3f}s")
            if emitted == len(trace.events):
                assert roster == trace.final
                report(f"COMPLETE emitted={emitted}/{len(trace.events)}")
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
            command, args = parse_command(raw.rstrip(b"\r").decode("utf-8", errors="replace"))
            if start_gate is not None and not start_gate.is_set():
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
            elif registered and command == "JOIN" and args:
                for ch in args[0].split(","):
                    if ch not in CHANNELS or ch in joined:
                        continue
                    joined.add(ch)
                    send(f":{nick}!client@localhost JOIN {ch}")
                    numeric("331", f"{ch} :No topic")
                    names(ch)
                    report(f"JOIN {ch}")
                if joined == set(CHANNELS):
                    report("READY all channels joined")
            elif registered and command == "NAMES":
                for ch in (args[0].split(",") if args else sorted(joined)):
                    if ch in joined:
                        names(ch)
            elif registered and command == "MODE" and args and args[0] in joined:
                if len(args) == 1:
                    numeric("324", f"{args[0]} +nt")
                elif args[1] in ("+b", "b"):
                    numeric("368", f"{args[0]} :End of ban list")
            elif registered and command == "WHO":
                target = args[0] if args else CHANNEL
                for user in sorted(roster.get(target, ())):
                    ident, host = mask(user).split("!", 1)[1].split("@", 1)
                    numeric("352", f"{target} {ident} {host} {SERVER} {user} H :0 Fixture user")
                numeric("315", f"{target} :End of WHO")
            elif registered and command == "WHOIS" and args:
                target = args[-1]
                if any(target in users for users in roster.values()):
                    ident, host = mask(target).split("!", 1)[1].split("@", 1)
                    numeric("311", f"{target} {ident} {host} * :Fixture user")
                    numeric("318", f"{target} :End of WHOIS")
                else:
                    numeric("401", f"{target} :No such nick")
            # No client messages or moderation commands are logged or applied.
            if got_nick and got_user and not cap and not registered:
                registered = True
                numeric("001", f":Welcome {nick}")
                numeric("005", "CHANTYPES=# PREFIX=(ov)@+ CASEMAPPING=rfc1459 CHANMODES=b,k,l,imnpst :supported")
                numeric("376", ":End of MOTD")
                if start_gate is not None:
                    report("REGISTERED")
    return emitted


def check_wire(gated, trace=None):
    server, client = socket.socketpair()
    gate = threading.Event() if gated else None
    joined = threading.Event()
    if trace is None:
        trace = workload(rate=100, count=96)
    result, errors, sends = [], [], []

    def report(line):
        if line.startswith("READY "):
            joined.set()

    def worker():
        try:
            with server:
                result.append(serve_connection(server, trace, 0, report, gate,
                                               lambda number,at:sends.append((number,at))))
        except Exception as error:
            errors.append(error)

    thread = threading.Thread(target=worker)
    thread.start()
    try:
        with client:
            client.settimeout(3)
            client.sendall(b"CAP LS 302\r\nNICK testclient\r\nUSER test 0 * :test\r\nCAP END\r\n"
                           b"JOIN :#bench,#bench2\r\n")
            assert not joined.wait(0.1), "Fixture started before third JOIN"
            client.sendall(b"JOIN #bench3\r\n")
            assert joined.wait(2)
            before = b""
            if gated:
                while select.select([client], [], [], 0.1)[0]:
                    before += client.recv(4096)
                assert not any((e.line + "\r\n").encode() in before for e in trace.events)
                gate.set()
            wire = before
            expected = [(e.line + "\r\n").encode() for e in trace.events]
            while expected[-1] not in wire:
                chunk = client.recv(4096)
                assert chunk, "Fixture closed early"
                wire += chunk
            assert b" 001 testclient " in wire
            for ch in CHANNELS:
                assert f" 366 testclient {ch} ".encode() in wire
            # Strip registration/numerics/self joins, but retain server MODE/KICK.
            actual = [line + b"\r\n" for line in wire.split(b"\r\n")
                      if line.split()[1:2] in ([b"PRIVMSG"], [b"NOTICE"], [b"PART"], [b"QUIT"],
                                               [b"MODE"], [b"NICK"], [b"KICK"], [b"JOIN"])
                      and not line.startswith(b":testclient!")]
            assert actual == expected
            client.sendall(b"QUIT :done\r\n")
    finally:
        thread.join(6)
    assert not thread.is_alive() and not errors and result == [len(trace.events)], (errors, result)
    assert [n for n,_ in sends]==[e.message for e in trace.events if e.message>=0]
    assert all(a[1]<=b[1] for a,b in zip(sends,sends[1:]))


def self_test():
    assert parse_command("JOIN :#bench") == ("JOIN", ["#bench"])
    assert parse_command("CAP :END") == ("CAP", ["END"])
    assert parse_command("WHO :#bench") == ("WHO", ["#bench"])
    assert parse_command("USER test 0 * :Fixture client") == ("USER", ["test", "0", "*", "Fixture client"])
    assert parse_command("PING :a b") == ("PING", ["a b"])
    assert parse_command(" ") == ("", [])
    for profile in PROFILES:
        trace = workload(profile)
        assert trace.digest == workload(profile).digest
        assert all(len(e.line.encode()) <= 510 for e in trace.events)
        assert all(trace.manifest()["messages"][ch] for ch in CHANNELS)
        assert all(a.due < b.due for a,b in zip(trace.events, trace.events[1:]))
        print(profile, json.dumps(trace.summary()), trace.digest)
    peaks = workload("peaks")
    assert peaks.summary()[-1]["channel_events"] == 450
    assert peaks.summary()[-1]["wire_events"] == 150
    assert all(not set(SHARED) & users for users in peaks.final.values())
    check_wire(False)
    check_wire(True)
    check_wire(True,AutoModV2Workload("burst1"))
    # Exercise the entire peak trace (including actual QUIT updates) over a
    # socket, speeding up the schedule only for this host correctness check.
    peaks.events = [replace(e, due=e.due / 1000) for e in peaks.events]
    check_wire(True, peaks)
    print("Fixture protocol, pacing, three-channel gate and synthetic expectations passed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=16667)
    parser.add_argument("--profile", choices=PROFILES, default="normal")
    parser.add_argument("--rate", type=int)
    parser.add_argument("--events", type=int)
    parser.add_argument("--start-delay", type=int, default=15)
    parser.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return
    try:
        trace = workload(args.profile, args.rate, args.events)
        if not 1024 <= args.port <= 65535 or not 0 <= args.start_delay <= 120:
            raise ValueError("Invalid port or start delay")
    except ValueError as error:
        parser.error(str(error))
    print(json.dumps(trace.summary()), flush=True)
    with socket.socket() as listener:
        listener.bind((HOST, args.port))
        listener.listen(1)
        print(f"Listening on {HOST}:{args.port}; join {', '.join(CHANNELS)}", flush=True)
        client, _ = listener.accept()
        with client:
            emitted = serve_connection(client, trace, args.start_delay,
                                       lambda message: print(message, flush=True))
        if emitted != len(trace.events):
            raise SystemExit(f"INCOMPLETE emitted={emitted}/{len(trace.events)}")


if __name__ == "__main__":
    main()
