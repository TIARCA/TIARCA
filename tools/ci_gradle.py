#!/usr/bin/env python3
"""CI-only Gradle retry on a transport or resolution failure at the selected Maven Central URL.

Keep successful report stdout clean. A failed attempt's output goes to stderr,
and the next invocation in this job reuses the last successful endpoint.
"""
import os
from pathlib import Path
import re
import subprocess
import sys

REPOSITORIES = {
    "central": "https://repo.maven.apache.org/maven2",
    "google-us": "https://maven-central.storage-download.googleapis.com/maven2",
    "google-eu": "https://maven-central-eu.storage-download.googleapis.com/maven2",
}
INIT = Path(__file__).resolve().with_name("ci_maven_mirror.init.gradle")
TRANSIENT = re.compile(
    r"Received status code (?:408|429|500|502|503|504)\b"
    r"|Connect timed out|Read timed out|Connection reset|Connection refused"
    r"|Temporary failure in name resolution|UnknownHostException", re.IGNORECASE
)


def retryable(output, endpoint):
    """Match a Gradle resource or missing-module error tied to this endpoint."""
    lines = output.splitlines()
    url = REPOSITORIES[endpoint] + "/"
    for index, line in enumerate(lines):
        # Gradle may collapse failed HTTP lookups into a missing-module
        # report, with no status code. Retry the same coordinates only if
        # the selected endpoint is in that module's actual search list.
        # This is not proof of an outage, and exhaustion remains an error.
        if re.match(r"\s*(?:>\s*)?Could not find \S+:\S+:\S+\.\s*$", line):
            if index + 1 < len(lines) and lines[index + 1].strip() == "Searched in the following locations:":
                for location in lines[index + 2:]:
                    location = location.strip()
                    if not location.startswith("- "):
                        break
                    if location[2:].startswith(url):
                        return True
        if url not in line or not re.search(r"Could not (?:GET|HEAD|get resource)\b", line):
            continue
        chain = [line]
        for following in lines[index + 1:index + 4]:
            # Do not attribute another repository's failure to Central.
            if "https://" in following and url not in following:
                break
            chain.append(following)
        detail = "\n".join(chain)
        if TRANSIENT.search(detail):
            return True
        # A mirror may temporarily lag Central. Explicit HTTP 404 from a
        # mirror may retry elsewhere; structured missing-module reports above
        # also qualify when they list the selected endpoint.
        if endpoint != "central" and re.search(r"Received status code 404\b", detail):
            return True
    return False


def command_for(endpoint, args):
    command = ["gradle", "--console=plain"]
    if endpoint != "central":
        command += ["--init-script", str(INIT), "-Dtiarca.ci.maven.mirror=" + endpoint]
    return command + list(args)


def run_gradle(args, state, runner=None, stdout=None, stderr=None):
    runner = subprocess.run if runner is None else runner
    stdout = sys.stdout if stdout is None else stdout
    stderr = sys.stderr if stderr is None else stderr
    endpoints = list(REPOSITORIES)
    selected = state.read_text(encoding="utf-8").strip() if state.exists() else "central"
    if selected not in REPOSITORIES:
        raise ValueError("Invalid Maven endpoint in job state")
    offset = endpoints.index(selected)
    order = endpoints[offset:] + endpoints[:offset]
    for index, endpoint in enumerate(order):
        print(f"CI Gradle Maven endpoint: {endpoint} ({REPOSITORIES[endpoint]})",
              file=stderr, flush=True)
        result = runner(command_for(endpoint, args), stdout=subprocess.PIPE,
                        stderr=subprocess.PIPE, text=True, encoding="utf-8", errors="replace")
        output = result.stdout or ""
        errors = result.stderr or ""
        if result.returncode == 0:
            state.write_text(endpoint + "\n", encoding="utf-8")
            stdout.write(output)
            stderr.write(errors)
            return 0
        if index + 1 == len(order) or not retryable(output + "\n" + errors, endpoint):
            stdout.write(output)
            stderr.write(errors)
            return result.returncode
        # Never put a failed attempt's Gradle report into the redirected
        # stdout of a later successful dependency inventory.
        stderr.write(output)
        stderr.write(errors)
        print(f"Maven resolution failure at {endpoint}; retry with {order[index + 1]}",
              file=stderr, flush=True)
    raise AssertionError("Maven endpoint list is empty")


def main():
    if len(sys.argv) < 2:
        raise SystemExit("usage: ci_gradle.py GRADLE_ARGUMENTS...")
    state = Path(os.environ["RUNNER_TEMP"]) / "tiarca-ci-maven-endpoint"
    return run_gradle(sys.argv[1:], state)


if __name__ == "__main__":
    sys.exit(main())
