"""Has a speech-to-text model listen to the voice samples, to check that the words come through.

    python3 phone/test/hear_voice.py FOLDER   (needs faster-whisper)
"""

import pathlib
import re
import sys
import wave

import numpy
from faster_whisper import WhisperModel

SAID = "hello i'm sally this is how i sound when i read to you your meeting is on tuesday at half past ten and the weather should be warm"


def words(text):
    text = text.lower().replace("10:30", "half past ten").replace("10 30", "half past ten")
    return re.findall(r"[a-z']+|\d+", re.sub(r"\b10\b", "ten", text))


def sound(path):
    """The sample as the model wants it: numbers, 16,000 a second."""
    with wave.open(str(path)) as file:
        rate = file.getframerate()
        samples = numpy.frombuffer(file.readframes(file.getnframes()), dtype=numpy.int16).astype(numpy.float32) / 32768
    wanted = numpy.arange(0, len(samples), rate / 16000)
    return numpy.interp(wanted, numpy.arange(len(samples)), samples).astype(numpy.float32)


if __name__ == "__main__":
    folder = pathlib.Path(sys.argv[1])
    print((folder / "times.txt").read_text())
    model = WhisperModel("base.en", compute_type="int8")
    worst = 1.0
    for sample in sorted(folder.glob("sample-*.wav")):
        heard = " ".join(part.text for part in model.transcribe(sound(sample))[0]).strip()
        got = words(heard)
        share = sum(word in got for word in words(SAID)) / len(words(SAID))
        worst = min(worst, share)
        print(f"{sample.stem}: {share:.0%} of the words. Heard: {heard}")
    sys.exit(0 if worst >= 0.8 else f"Too many words were lost: {worst:.0%}")
