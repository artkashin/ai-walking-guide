"""Reproducible, synthetic mic input. WebRTC VAD is a local proxy, not the cloud model."""
import ctypes as C
from ctypes.util import find_library

import numpy as np
from scipy.signal import butter, sosfilt

RATE = 16000
SAMPLES = RATE // 50  # 20 ms


def environment(seed, seconds=900):
    """Mono signed PCM16. No words or external recordings. Keep only one second in memory."""
    rng = np.random.default_rng(seed)
    wind = butter(2, 130, fs=RATE, output="sos")
    road = butter(2, [120, 2300], fs=RATE, btype="bandpass", output="sos")
    wz, rz = np.zeros((len(wind), 2)), np.zeros((len(road), 2))
    for second in range(seconds):
        t = second + np.arange(RATE) / RATE
        air, wz = sosfilt(wind, rng.standard_normal(RATE), zi=wz)
        tires, rz = sosfilt(road, rng.standard_normal(RATE), zi=rz)
        gust = np.exp(-((t % 23 - 9) / 1.4) ** 2)
        car = np.exp(-((t % 47 - 19) / 2.8) ** 2)
        step = np.exp(-(t % .71) / .037)
        tap = np.exp(-(t % 17.3) / .009)
        wave = air * (.012 + .49 * gust) + tires * (.003 + .12 * car + .38 * tap)
        wave += .14 * step * np.sin(2 * np.pi * 86 * t)
        yield np.ascontiguousarray(np.clip(wave * 32767, -32768, 32767), dtype=np.int16)


def detect(seed=17, mode=2):
    """Return half-open runs of voice activity in 20 ms frames."""
    path = find_library("webrtc-audio-processing-1")
    if not path:
        raise RuntimeError("Need libwebrtc-audio-processing-1 with the WebRtcVad C API")
    api = C.CDLL(path)
    ptr = C.c_void_p
    api.WebRtcVad_Create.restype = ptr
    api.WebRtcVad_Init.argtypes = [ptr]
    api.WebRtcVad_set_mode.argtypes = [ptr, C.c_int]
    api.WebRtcVad_Process.argtypes = [ptr, C.c_int, ptr, C.c_size_t]
    api.WebRtcVad_Free.argtypes = [ptr]
    api.WebRtcVad_Free.restype = None
    state = api.WebRtcVad_Create()
    if not state:
        raise MemoryError("WebRTC VAD")
    start, runs, i = None, [], 0
    try:
        if api.WebRtcVad_Init(state) or api.WebRtcVad_set_mode(state, mode):
            raise RuntimeError("Cannot initialize VAD")
        for block in environment(seed):
            for address in range(block.ctypes.data, block.ctypes.data + block.nbytes, SAMPLES * 2):
                voice = api.WebRtcVad_Process(state, RATE, address, SAMPLES)
                if voice not in (0, 1):
                    raise RuntimeError("Invalid VAD frame")
                if voice and start is None:
                    start = i
                elif not voice and start is not None:
                    runs.append((start, i))
                    start = None
                i += 1
        if start is not None:
            runs.append((start, i))
        return runs
    finally:
        api.WebRtcVad_Free(state)
