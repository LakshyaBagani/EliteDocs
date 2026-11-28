import { Client, type IMessage, type StompSubscription } from "@stomp/stompjs";
import SockJS from "sockjs-client";

// SockJS endpoint (http/https URL, not ws://)
const WS_URL = import.meta.env.VITE_WS_URL || "http://localhost:8080/ws";

type MessageHandler = (message: IMessage) => void;

class WebSocketService {
    private client: Client | null = null;
    // Subscriptions the app wants; (re)applied on every connect, so they survive reconnects
    private handlers: Map<string, MessageHandler> = new Map();
    // Subscriptions live on the current STOMP connection
    private subscriptions: Map<string, StompSubscription> = new Map();
    private connectListeners: Set<() => void> = new Set();
    private disconnectListeners: Set<() => void> = new Set();

    connect(onConnect?: () => void, onDisconnect?: () => void): void {
        if (onConnect) this.connectListeners.add(onConnect);
        if (onDisconnect) this.disconnectListeners.add(onDisconnect);

        if (this.client) {
            if (this.client.connected) onConnect?.();
            return;
        }

        const client = new Client({
            webSocketFactory: () => new SockJS(WS_URL),
            // Read the token on every (re)connect so a refreshed token is used
            beforeConnect: () => {
                client.connectHeaders = {
                    Authorization: `Bearer ${localStorage.getItem("accessToken")}`,
                };
            },
            reconnectDelay: 3000,
            heartbeatIncoming: 10000,
            heartbeatOutgoing: 10000,
            onConnect: () => {
                console.log("WebSocket connected");
                this.subscriptions.clear();
                this.handlers.forEach((handler, destination) => this.subscribeNow(destination, handler));
                this.connectListeners.forEach((listener) => listener());
            },
            onStompError: (frame) => {
                console.error("STOMP error:", frame.headers["message"]);
            },
            onWebSocketClose: () => {
                this.subscriptions.clear();
                this.disconnectListeners.forEach((listener) => listener());
            },
            onDisconnect: () => {
                console.log("WebSocket disconnected");
            },
        });
        this.client = client;
        client.activate();
    }

    disconnect(): void {
        this.subscriptions.forEach((sub) => sub.unsubscribe());
        this.subscriptions.clear();
        this.handlers.clear();
        this.connectListeners.clear();
        this.disconnectListeners.clear();
        this.client?.deactivate();
        this.client = null;
    }

    /** Subscribe now if connected, otherwise as soon as the connection is (re)established. */
    subscribe(destination: string, callback: MessageHandler): void {
        if (this.handlers.has(destination)) {
            return;
        }
        this.handlers.set(destination, callback);
        if (this.client?.connected) {
            this.subscribeNow(destination, callback);
        }
    }

    unsubscribe(destination: string): void {
        this.handlers.delete(destination);
        const sub = this.subscriptions.get(destination);
        if (sub) {
            if (this.client?.connected) sub.unsubscribe();
            this.subscriptions.delete(destination);
        }
    }

    send(destination: string, body: object): boolean {
        if (!this.client?.connected) {
            console.warn("WebSocket not connected, cannot send to", destination);
            return false;
        }
        this.client.publish({
            destination,
            body: JSON.stringify(body),
        });
        return true;
    }

    isConnected(): boolean {
        return this.client?.connected ?? false;
    }

    private subscribeNow(destination: string, callback: MessageHandler): void {
        if (!this.client) return;
        const subscription = this.client.subscribe(destination, callback);
        this.subscriptions.set(destination, subscription);
    }
}

export const websocketService = new WebSocketService();
