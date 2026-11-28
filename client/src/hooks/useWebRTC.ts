import { useRef, useState, useCallback, useEffect } from "react";
import { websocketService } from "../services/websocketService";
import type { SignalMessage } from "../types";

// STUN is enough when both peers can reach each other directly. Users behind symmetric NAT or
// strict firewalls also need a TURN relay: set VITE_TURN_URLS (comma-separated, e.g.
// "turn:turn.example.com:3478,turns:turn.example.com:5349") plus VITE_TURN_USERNAME / VITE_TURN_CREDENTIAL.
// (The previous free openrelay.metered.ca entries no longer resolve to a working server.)
function buildIceServers(): RTCIceServer[] {
    const servers: RTCIceServer[] = [
        { urls: ["stun:stun.l.google.com:19302", "stun:stun1.l.google.com:19302"] },
    ];
    const turnUrls = (import.meta.env.VITE_TURN_URLS || "")
        .split(",")
        .map((u: string) => u.trim())
        .filter(Boolean);
    if (turnUrls.length > 0) {
        servers.push({
            urls: turnUrls,
            username: import.meta.env.VITE_TURN_USERNAME,
            credential: import.meta.env.VITE_TURN_CREDENTIAL,
        });
    }
    return servers;
}

const ICE_SERVERS: RTCConfiguration = { iceServers: buildIceServers() };

interface UseWebRTCOptions {
    appointmentId: string;
    currentUserId: string;
    isInitiator: boolean; // doctor is initiator
}

// Every offer starts a new negotiation "session"; answers and ICE candidates carry its id
// so messages from an older attempt (e.g. before a reload) are ignored.
interface SessionPayload {
    sid: string;
    description?: RTCSessionDescriptionInit;
    candidate?: RTCIceCandidateInit;
}

const newSessionId = () =>
    typeof crypto !== "undefined" && "randomUUID" in crypto
        ? crypto.randomUUID()
        : `${Date.now()}-${Math.random().toString(36).slice(2)}`;

/*
 * Signaling protocol (over /topic/signal/{appointmentId}):
 *  - Whoever joins sends "ready". The doctor answers a patient's "ready" with a fresh offer;
 *    the patient answers a doctor's "ready" by dropping any stale connection and sending "ready" back.
 *    So it doesn't matter who joins first, and either side can reload and rejoin.
 *  - "leave" tells the other side to drop the connection and wait.
 */
export function useWebRTC({ appointmentId, currentUserId, isInitiator }: UseWebRTCOptions) {
    const [localStream, setLocalStream] = useState<MediaStream | null>(null);
    const [remoteStream, setRemoteStream] = useState<MediaStream | null>(null);
    const [isAudioEnabled, setIsAudioEnabled] = useState(true);
    const [isVideoEnabled, setIsVideoEnabled] = useState(true);
    const [isCallActive, setIsCallActive] = useState(false);
    const [connectionState, setConnectionState] = useState<string>("new");

    const pcRef = useRef<RTCPeerConnection | null>(null);
    const localStreamRef = useRef<MediaStream | null>(null);
    const sessionIdRef = useRef<string | null>(null);
    const pendingCandidates = useRef<SessionPayload[]>([]);
    const activeRef = useRef(false);
    const signalTopic = `/topic/signal/${appointmentId}`;

    const sendSignal = useCallback(
        (type: SignalMessage["type"], payload?: SessionPayload) => {
            return websocketService.send(`/app/signal/${appointmentId}`, {
                type,
                appointmentId,
                payload: payload ? JSON.stringify(payload) : undefined,
            });
        },
        [appointmentId]
    );

    const closePeer = useCallback((clearPending = true) => {
        const pc = pcRef.current;
        if (pc) {
            pc.onicecandidate = null;
            pc.ontrack = null;
            pc.onconnectionstatechange = null;
            pc.close();
        }
        pcRef.current = null;
        if (clearPending) pendingCandidates.current = [];
        setRemoteStream(null);
        setConnectionState("new");
    }, []);

    const createPeer = useCallback(
        (sid: string, clearPending: boolean) => {
            closePeer(clearPending);
            const stream = localStreamRef.current;
            if (!stream) throw new Error("No local media stream");

            const pc = new RTCPeerConnection(ICE_SERVERS);
            pcRef.current = pc;
            sessionIdRef.current = sid;

            stream.getTracks().forEach((track) => pc.addTrack(track, stream));

            const remote = new MediaStream();
            pc.ontrack = (event) => {
                remote.addTrack(event.track);
                setRemoteStream(new MediaStream(remote.getTracks()));
            };

            pc.onicecandidate = (event) => {
                if (event.candidate && pcRef.current === pc) {
                    sendSignal("ice-candidate", { sid, candidate: event.candidate.toJSON() });
                }
            };

            pc.onconnectionstatechange = () => {
                if (pcRef.current !== pc) return;
                setConnectionState(pc.connectionState);
                // Connection dropped for good (network change, peer crashed): ask for a fresh offer
                if (pc.connectionState === "failed" && !isInitiator && activeRef.current) {
                    sendSignal("ready");
                }
            };

            return pc;
        },
        [closePeer, sendSignal, isInitiator]
    );

    const flushCandidates = useCallback(async (pc: RTCPeerConnection, sid: string) => {
        const queued = pendingCandidates.current;
        pendingCandidates.current = [];
        for (const item of queued) {
            if (item.sid !== sid || !item.candidate) continue;
            try {
                await pc.addIceCandidate(item.candidate);
            } catch (err) {
                console.warn("Ignoring ICE candidate:", err);
            }
        }
    }, []);

    const sendOffer = useCallback(async () => {
        const sid = newSessionId();
        const pc = createPeer(sid, true);
        const offer = await pc.createOffer();
        await pc.setLocalDescription(offer);
        sendSignal("offer", { sid, description: offer });
    }, [createPeer, sendSignal]);

    const handleSignalMessage = useCallback(
        async (signal: SignalMessage) => {
            // Ignore our own messages and anything that arrives while we're not in the call
            if (signal.senderUserId === currentUserId || !activeRef.current) return;

            try {
                const payload: SessionPayload | null = signal.payload ? JSON.parse(signal.payload) : null;

                switch (signal.type) {
                    case "ready":
                        if (isInitiator) {
                            await sendOffer();
                        } else {
                            // The doctor (re)joined: any connection we have is stale
                            closePeer();
                            sendSignal("ready");
                        }
                        break;

                    case "offer": {
                        if (isInitiator || !payload?.description) return;
                        // Keep candidates that raced ahead of this offer
                        const pc = createPeer(payload.sid, false);
                        await pc.setRemoteDescription(payload.description);
                        await flushCandidates(pc, payload.sid);
                        const answer = await pc.createAnswer();
                        await pc.setLocalDescription(answer);
                        sendSignal("answer", { sid: payload.sid, description: answer });
                        break;
                    }

                    case "answer": {
                        const pc = pcRef.current;
                        if (!isInitiator || !pc || !payload?.description) return;
                        if (payload.sid !== sessionIdRef.current || pc.signalingState !== "have-local-offer") return;
                        await pc.setRemoteDescription(payload.description);
                        await flushCandidates(pc, payload.sid);
                        break;
                    }

                    case "ice-candidate": {
                        if (!payload?.candidate) return;
                        const pc = pcRef.current;
                        if (pc && pc.remoteDescription && payload.sid === sessionIdRef.current) {
                            try {
                                await pc.addIceCandidate(payload.candidate);
                            } catch (err) {
                                console.warn("Ignoring ICE candidate:", err);
                            }
                        } else {
                            // No remote description yet, or it belongs to an offer we haven't seen yet
                            pendingCandidates.current.push(payload);
                        }
                        break;
                    }

                    case "leave":
                        closePeer();
                        break;
                }
            } catch (err) {
                console.error("Error handling signal:", err);
            }
        },
        [currentUserId, isInitiator, sendOffer, closePeer, sendSignal, createPeer, flushCandidates]
    );

    // The subscription outlives renders; always dispatch to the latest handler
    const handleSignalRef = useRef(handleSignalMessage);
    useEffect(() => {
        handleSignalRef.current = handleSignalMessage;
    }, [handleSignalMessage]);

    const startCall = useCallback(async () => {
        const stream = await navigator.mediaDevices.getUserMedia({
            video: true,
            audio: true,
        });
        localStreamRef.current = stream;
        setLocalStream(stream);
        setIsAudioEnabled(true);
        setIsVideoEnabled(true);
        activeRef.current = true;
        setIsCallActive(true);

        websocketService.subscribe(signalTopic, (message) => {
            handleSignalRef.current(JSON.parse(message.body));
        });

        // Announce ourselves; the other side (if present) starts negotiation
        sendSignal("ready");
    }, [signalTopic, sendSignal]);

    /** After a signaling reconnect: re-announce only if the media connection isn't up. */
    const rejoinIfDisconnected = useCallback(() => {
        if (!activeRef.current) return;
        const state = pcRef.current?.connectionState;
        if (state !== "connected" && state !== "connecting") {
            sendSignal("ready");
        }
    }, [sendSignal]);

    const stopLocalMedia = useCallback(() => {
        localStreamRef.current?.getTracks().forEach((track) => track.stop());
        localStreamRef.current = null;
    }, []);

    const endCall = useCallback(() => {
        if (activeRef.current) sendSignal("leave");
        activeRef.current = false;
        closePeer();
        stopLocalMedia();
        sessionIdRef.current = null;

        setLocalStream(null);
        setIsCallActive(false);
        setConnectionState("closed");

        websocketService.unsubscribe(signalTopic);
    }, [sendSignal, closePeer, stopLocalMedia, signalTopic]);

    const toggleAudio = useCallback(() => {
        if (localStreamRef.current) {
            localStreamRef.current.getAudioTracks().forEach((track) => {
                track.enabled = !track.enabled;
            });
            setIsAudioEnabled((prev) => !prev);
        }
    }, []);

    const toggleVideo = useCallback(() => {
        if (localStreamRef.current) {
            localStreamRef.current.getVideoTracks().forEach((track) => {
                track.enabled = !track.enabled;
            });
            setIsVideoEnabled((prev) => !prev);
        }
    }, []);

    // Tell the other side when this tab goes away (reload, close), then clean up on unmount
    useEffect(() => {
        const onPageHide = () => {
            if (activeRef.current) sendSignal("leave");
        };
        window.addEventListener("pagehide", onPageHide);
        return () => {
            window.removeEventListener("pagehide", onPageHide);
            if (activeRef.current) sendSignal("leave");
            activeRef.current = false;
            localStreamRef.current?.getTracks().forEach((track) => track.stop());
            pcRef.current?.close();
        };
    }, [sendSignal]);

    return {
        localStream,
        remoteStream,
        isCallActive,
        isAudioEnabled,
        isVideoEnabled,
        connectionState,
        startCall,
        endCall,
        rejoinIfDisconnected,
        toggleAudio,
        toggleVideo,
        handleSignalMessage,
    };
}
