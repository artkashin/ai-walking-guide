package com.artkashin.aiwalkingguide.m02s;

import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioTrack;

/** Exercise the communication output path without playing the captured microphone.
 * Finite silence outlasts the bounded 9 s mic + 30 s setup + 20 s preview.
 */
final class CallOutput {
    static AudioTrack start(AudioDeviceInfo target, int rate) {
        AudioTrack track=new AudioTrack.Builder()
            .setAudioAttributes(new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setSampleRate(rate).build())
            .setBufferSizeInBytes(rate*2)
            .setTransferMode(AudioTrack.MODE_STATIC).build();
        try {
            if(track.write(new short[rate],0,rate)!=rate ||
                    track.setLoopPoints(0,rate,64)!=AudioTrack.SUCCESS ||
                    !track.setPreferredDevice(target))
                throw new IllegalStateException("Output setup");
            track.play();
            return track;
        } catch(RuntimeException e) {
            track.release();
            throw e;
        }
    }
    static String route(AudioTrack track, AudioDeviceInfo target) {
        try {
            AudioDeviceInfo actual=track.getRoutedDevice();
            if(actual==null) return " · выход ещё не выбран";
            if(actual.getType()==AudioDeviceInfo.TYPE_BLUETOOTH_SCO && actual.getId()==target.getId())
                return " · выход на очки подтверждён";
            return " · выход на очки не подтверждён, тип "+actual.getType();
        } catch(RuntimeException ignored) { return " · выход неизвестен"; }
    }
}
