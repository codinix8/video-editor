#!/usr/bin/env python3
"""Generates the BabaCut background-music library: original, royalty-free synth loops.

Output: docs/music/<id>.ogg (seamless Vorbis loops) and docs/music/index.json.
Run from the repo root: python3 tools/make_music_library.py   (needs numpy + ffmpeg with libvorbis)
"""
import json, os, subprocess, numpy as np

SR = 44100
OUT = os.path.join(os.path.dirname(__file__), "..", "docs", "music")

def note(f, t, kind="pad", a=0.01, d=0.3, s=0.6, r=0.3):
    """One note with ADSR; kind: pad (saw+tri soft), pluck (decaying), bass (sine+sq), bell."""
    n = len(t)
    if kind == "pad":
        w = 0.5 * np.sin(2 * np.pi * f * t) + 0.25 * np.sin(2 * np.pi * 2 * f * t) + 0.15 * sawtooth(f * 1.002, t)
    elif kind == "pluck":
        w = sawtooth(f, t) * np.exp(-3.0 * t) + 0.3 * np.sin(2 * np.pi * f * t) * np.exp(-2.0 * t)
    elif kind == "bass":
        w = 0.8 * np.sin(2 * np.pi * f * t) + 0.2 * np.sign(np.sin(2 * np.pi * f * t)) * np.exp(-4 * t)
    else:  # bell
        w = np.sin(2 * np.pi * f * t) * np.exp(-2.5 * t) + 0.4 * np.sin(2 * np.pi * 2.76 * f * t) * np.exp(-6 * t)
    env = np.ones(n)
    ai, di, ri = int(a * SR), int(d * SR), int(r * SR)
    env[:ai] = np.linspace(0, 1, ai)
    env[ai:ai + di] = np.linspace(1, s, di)
    env[ai + di:n - ri] = s
    env[n - ri:] = np.linspace(s, 0, ri)
    return w * env

def sawtooth(f, t):
    return 2 * ((f * t) % 1.0) - 1

def chord_freqs(root_midi, kind):
    iv = {"maj": [0, 4, 7], "min": [0, 3, 7], "maj7": [0, 4, 7, 11], "min7": [0, 3, 7, 10], "sus2": [0, 2, 7], "add9": [0, 4, 7, 14]}[kind]
    return [440 * 2 ** ((root_midi + i - 69) / 12) for i in iv]

def kick(t):  # decaying sine sweep
    f = 120 * np.exp(-30 * t) + 45
    return np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-8 * t)

def hat(t, bright=True):
    n = np.random.default_rng(1).uniform(-1, 1, len(t))
    e = np.exp(-(60 if bright else 25) * t)
    return n * e * 0.4

def snare(t):
    n = np.random.default_rng(2).uniform(-1, 1, len(t))
    return (n * np.exp(-18 * t) * 0.6 + np.sin(2 * np.pi * 190 * t) * np.exp(-25 * t) * 0.5)

def place(buf, start, sig, gain=1.0):
    i = int(start * SR)
    j = min(len(buf), i + len(sig))
    if j > i:
        buf[i:j] += sig[: j - i] * gain

def render(bpm, bars, prog, style, seed=0):
    beat = 60 / bpm
    bar = 4 * beat
    total = bars * bar
    t_total = int(total * SR)
    L = np.zeros(t_total); R = np.zeros(t_total)
    rng = np.random.default_rng(seed)
    for b in range(bars):
        root, kind = prog[b % len(prog)]
        fs = chord_freqs(root, kind)
        t0 = b * bar
        # pad chord (wraps across loop end to keep it seamless: notes shorter than the bar)
        if style in ("pad", "lofi", "synthwave", "ambient"):
            tt = np.linspace(0, bar, int(bar * SR), endpoint=False)
            for k, f in enumerate(fs):
                w = note(f, tt, "pad", a=0.3, d=0.5, s=0.7, r=0.4) * 0.12
                place(L, t0, w, 1.0 if k % 2 == 0 else 0.7); place(R, t0, w, 0.7 if k % 2 == 0 else 1.0)
        # bass on beats
        if style in ("lofi", "synthwave", "upbeat", "festival"):
            tb = np.linspace(0, beat * 0.9, int(beat * 0.9 * SR), endpoint=False)
            for q in range(4):
                if style == "synthwave" or q in (0, 2) or (style == "festival"):
                    w = note(fs[0] / 2, tb, "bass", a=0.005, d=0.1, s=0.5, r=0.1) * 0.25
                    place(L, t0 + q * beat, w); place(R, t0 + q * beat, w)
        # arpeggio / pluck melody
        if style in ("upbeat", "synthwave", "festival", "ambient"):
            steps = 8 if style != "ambient" else 4
            ts = np.linspace(0, bar / steps * 1.5, int(bar / steps * 1.5 * SR), endpoint=False)
            order = [0, 1, 2, 1, 0, 2, 1, 2]
            for q in range(steps):
                f = fs[order[q] % len(fs)] * (2 if style != "ambient" else 1)
                kind = "bell" if style == "ambient" else "pluck"
                w = note(f, ts, kind, a=0.005, d=0.2, s=0.4, r=0.2) * (0.10 if style != "ambient" else 0.08)
                pan = 0.5 + 0.4 * np.sin(q)
                place(L, t0 + q * bar / steps, w, 1 - pan * 0.6); place(R, t0 + q * bar / steps, w, 0.4 + pan * 0.6)
        # drums
        if style in ("lofi", "upbeat", "synthwave", "festival"):
            tk = np.linspace(0, 0.35, int(0.35 * SR), endpoint=False)
            for q in range(4):
                if q in (0, 2) or style == "festival":
                    place(L, t0 + q * beat, kick(tk), 0.5); place(R, t0 + q * beat, kick(tk), 0.5)
                if q in (1, 3):
                    place(L, t0 + q * beat, snare(tk), 0.25 if style == "lofi" else 0.35); place(R, t0 + q * beat, snare(tk), 0.3)
            th = np.linspace(0, 0.12, int(0.12 * SR), endpoint=False)
            for q in range(8):
                g = 0.18 if q % 2 == 0 else 0.1
                if style == "festival" and q % 2 == 1:
                    g = 0.25
                place(L, t0 + q * beat / 2, hat(th, bright=style != "lofi"), g * 0.8); place(R, t0 + q * beat / 2, hat(th, bright=style != "lofi"), g)
    # lo-fi: gentle low-pass + wow
    if style == "lofi":
        k = np.exp(-np.linspace(0, 5, 24)); k /= k.sum()
        L = np.convolve(L, k, mode="same"); R = np.convolve(R, k, mode="same")
    # soft limiter and normalise to -14 LUFS-ish (peak -1 dB)
    st = np.stack([L, R]); st = np.tanh(st * 1.6)
    st *= 0.89 / max(1e-6, np.abs(st).max())
    # seamless loop: short crossfade of the tail into the head
    xf = int(0.02 * SR)
    ramp = np.linspace(0, 1, xf)
    st[:, :xf] = st[:, :xf] * ramp + st[:, -xf:] * (1 - ramp)
    return st, total

TRACKS = [
    # id, title, style, bpm, bars, progression (midi root, kind), free
    ("sunrise", "Sunrise", "pad", 72, 8, [(60, "maj7"), (57, "min7"), (65, "maj7"), (67, "sus2")], True),
    ("city-lights", "City Lights", "lofi", 84, 8, [(57, "min7"), (62, "min7"), (65, "maj7"), (64, "min7")], True),
    ("open-road", "Open Road", "upbeat", 112, 8, [(60, "maj"), (67, "maj"), (57, "min"), (65, "maj")], True),
    ("night-drive", "Night Drive", "synthwave", 100, 8, [(57, "min"), (65, "maj"), (60, "maj"), (67, "maj")], False),
    ("calm-water", "Calm Water", "ambient", 60, 8, [(62, "add9"), (59, "min7"), (67, "maj7"), (64, "min7")], False),
    ("festival", "Festival", "festival", 124, 8, [(62, "min"), (65, "maj"), (69, "maj"), (67, "maj")], False),
]

def main():
    os.makedirs(OUT, exist_ok=True)
    index = []
    for i, (tid, title, style, bpm, bars, prog, free) in enumerate(TRACKS):
        st, total = render(bpm, bars, prog, style, seed=i)
        wav = os.path.join(OUT, tid + ".wav"); mp3 = os.path.join(OUT, tid + ".ogg")
        pcm = (st.T * 32767).astype(np.int16)
        import wave
        with wave.open(wav, "wb") as w:
            w.setnchannels(2); w.setsampwidth(2); w.setframerate(SR); w.writeframes(pcm.tobytes())
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", wav, "-codec:a", "libvorbis", "-q:a", "5", mp3], check=True)
        os.remove(wav)
        index.append({"id": tid, "title": title, "durationSec": round(total, 3), "file": tid + ".ogg", "free": free,
                      "bpm": bpm, "license": "Original BabaCut track (synthesised), royalty-free for BabaCut videos"})
        print(tid, f"{total:.1f}s", os.path.getsize(mp3) // 1024, "KB")
    with open(os.path.join(OUT, "index.json"), "w", encoding="utf-8") as f:
        json.dump({"version": 1, "tracks": index}, f, indent=2)

if __name__ == "__main__":
    main()
