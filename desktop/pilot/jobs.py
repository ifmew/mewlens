"""Single local controller; atomic, content-free progress files."""
from contextlib import contextmanager
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import tempfile

from .phone import Stop


def digest(value):
    return sha256(json.dumps(value, sort_keys=True, separators=(",", ":"),
                             allow_nan=False).encode()).hexdigest()


@contextmanager
def exclusive(directory):
    # A crashed process releases its lock. A stale PID file must never block resume.
    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    with (directory / ".controller.lock").open("a+b") as lock:
        lock.seek(0)
        try:
            if os.name == "nt":
                import msvcrt
                msvcrt.locking(lock.fileno(), msvcrt.LK_NBLCK, 1)
            else:
                import fcntl
                fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
        except OSError:
            raise Stop("controller_busy") from None
        yield


def atomic(path, value):
    fd, tmp = tempfile.mkstemp(dir=path.parent)
    try:
        with os.fdopen(fd, "w", encoding="utf-8") as stream:
            json.dump(value, stream, sort_keys=True)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(tmp, path)
    finally:
        Path(tmp).unlink(missing_ok=True)


class Job:
    def __init__(self, directory, name):
        if type(name) is not str or not re.fullmatch("[A-Za-z0-9_-]{1,64}", name):
            raise ValueError("invalid job name")
        self.directory = Path(directory)
        self.path = self.directory / f"job-{name}.json"
        self.cancelled = self.path.with_suffix(".cancel")

    def status(self):
        if not self.path.exists():
            return {"status": "missing"}
        data = json.loads(self.path.read_text(encoding="utf-8"))
        data.pop("plan", None)
        return data

    def cancel(self):
        if self.path.exists():
            self.cancelled.touch()
            return {"status": "stop_requested"}
        return {"status": "missing"}

    def start(self, plan, resume):
        if self.path.exists():
            data = json.loads(self.path.read_text(encoding="utf-8"))
            if data["plan"] != plan:
                raise Stop("plan_changed")
            if data["status"] == "completed":
                return data
            if not resume:
                raise Stop("resume_required")
        elif resume:
            raise Stop("job_missing")
        else:
            data = dict(plan=plan, step=0, offset=0, pending=None, actions=0, frames=0, checks=0)
        self.cancelled.unlink(missing_ok=True)
        data.update(status="running", reason=None)
        atomic(self.path, data)
        return data
