"""Small stand-ins that several tests share."""

from core.workers import Look


class Working:
    """A worker that takes every job and never finishes."""

    recall_only_looks = True

    def start(self, job, words):
        return job

    def look(self, job):
        return Look("working")

    def steps(self, job, seen, wake, linger):
        wake.wait(0.05)
        return [], seen

    def stop(self, job):
        pass


class Connected(dict):
    def about(self):
        return {name: {"connected": name in self} for name in ("mika", "hermes")}
