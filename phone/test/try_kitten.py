"""A one-off: how fast and how clear Kitten is beside Supertonic. Not part of the app.

    python3 phone/test/try_kitten.py FOLDER   (after VoiceTryTest; needs sherpa-onnx 2, which has no eSpeak)
"""

import array
import pathlib
import re
import sys
import tarfile
import tempfile
import time
import urllib.request
import wave

import sherpa_onnx
from faster_whisper import WhisperModel

from hear_voice import SAID, sound, words

BASE = "https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/"
folder = pathlib.Path(sys.argv[1])
work = pathlib.Path(tempfile.mkdtemp())
pieces = (folder / "pieces.txt").read_text().splitlines()
shared = work / "lexicon-en-us.txt"
urllib.request.urlretrieve(BASE + shared.name, shared)
lines = shared.read_text(errors="replace").splitlines()
print(f"lexicon: {shared.stat().st_size / 1e6:.1f} MB, {len(lines)} lines, starts {lines[:3]}")
print("lexicon says of itself:", [line for line in lines if line.startswith("#")][:20])
known = {line.split()[0].lower() for line in lines if line.strip()}
for name in ["answer", "names"]:
    text = " ".join(pieces) if name == "answer" else "Emmanuel Edima Uyo Techma Supertonic Gemini Mika naira WhatsApp Infinix"
    said = re.findall(r"[a-z']+", text.lower())
    print(f"lexicon lacks, in the {name}: {sorted(set(said) - known)}")
ears = WhisperModel("base.en", compute_type="int8")

for name in ["kitten-nano-en-v0_8-int8", "kitten-nano-en-v0_8-fp32"]:
    archive = work / f"{name}.tar.bz2"
    urllib.request.urlretrieve(BASE + archive.name, archive)
    with tarfile.open(archive) as tar:
        tar.extractall(work, filter="data")
    model = work / name
    own = model / "lexicon.txt"
    lexicon = own if own.exists() else shared
    onnx = next(model.glob("*.onnx"))
    needed = [onnx, model / "voices.bin", model / "tokens.txt", lexicon]
    print(f"{name}: download {archive.stat().st_size / 1e6:.0f} MB, files Sally would need "
          f"{sum(f.stat().st_size for f in needed) / 1e6:.0f} MB, lexicon {'in the model' if own.exists() else 'shared'}")
    for threads in [4, 1]:
        tts = sherpa_onnx.OfflineTts(sherpa_onnx.OfflineTtsConfig(model=sherpa_onnx.OfflineTtsModelConfig(
            kitten=sherpa_onnx.OfflineTtsKittenModelConfig(
                model=str(onnx), voices=str(model / "voices.bin"), tokens=str(model / "tokens.txt"), lexicon=str(lexicon)),
            num_threads=threads)))
        seconds = took = 0.0
        for piece in pieces:
            start = time.time()
            audio = tts.generate(piece, sid=1, speed=1.0)
            took += time.time() - start
            seconds += len(audio.samples) / audio.sample_rate
        print(f"speed: {name}, {threads} threads: {seconds:.1f} s of speech made in {took:.1f} s")
    for sid in [0, 1, 2, 3]:
        audio = tts.generate("Hello, I'm Sally. This is how I sound when I read to you. "
                             "Your meeting is on Tuesday at half past ten, and the weather should be warm.", sid=sid, speed=1.0)
        path = folder / f"sample-{name}-{sid}.wav"
        with wave.open(str(path), "wb") as file:
            file.setnchannels(1)
            file.setsampwidth(2)
            file.setframerate(audio.sample_rate)
            file.writeframes(array.array("h", (int(max(-1.0, min(1.0, s)) * 32767) for s in audio.samples)).tobytes())
        heard = " ".join(part.text for part in ears.transcribe(sound(path))[0]).strip()
        got = words(heard)
        share = sum(word in got for word in words(SAID)) / len(words(SAID))
        print(f"{path.stem}: {share:.0%} of the words. Heard: {heard}")
