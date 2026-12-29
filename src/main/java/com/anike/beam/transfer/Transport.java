package com.anike.beam.transfer;

public enum Transport {
    /** Peer-to-peer WebRTC DataChannel between nearby devices. Never stored by the relay. */
    DIRECT,
    /** Stored temporarily on the server and delivered when the recipient collects it. */
    RELAY
}
