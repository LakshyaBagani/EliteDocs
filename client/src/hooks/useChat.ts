import { useState, useCallback, useEffect, useRef } from "react";
import { websocketService } from "../services/websocketService";
import { videoCallService } from "../services/videoCallService";
import type { ChatMessage } from "../types";

interface UseChatOptions {
    appointmentId: string;
}

// Merge by id and keep chronological order (history and live messages can overlap)
function mergeMessages(current: ChatMessage[], incoming: ChatMessage[]): ChatMessage[] {
    const byId = new Map(current.map((m) => [m.id, m]));
    incoming.forEach((m) => byId.set(m.id, m));
    return [...byId.values()].sort(
        (a, b) => new Date(a.createdAt).getTime() - new Date(b.createdAt).getTime()
    );
}

export function useChat({ appointmentId }: UseChatOptions) {
    const [messages, setMessages] = useState<ChatMessage[]>([]);
    const [isLoading, setIsLoading] = useState(true);
    const subscribed = useRef(false);

    const loadHistory = useCallback(async () => {
        try {
            const history = await videoCallService.getChatHistory(appointmentId);
            setMessages((prev) => mergeMessages(prev, history || []));
        } catch (err) {
            console.error("Failed to load chat history:", err);
        } finally {
            setIsLoading(false);
        }
    }, [appointmentId]);

    // Load chat history
    useEffect(() => {
        loadHistory();
    }, [loadHistory]);

    // Subscribe to real-time chat messages
    const subscribeToChat = useCallback(() => {
        if (subscribed.current) return;
        subscribed.current = true;

        websocketService.subscribe(
            `/topic/chat/${appointmentId}`,
            (message) => {
                const chatMessage: ChatMessage = JSON.parse(message.body);
                setMessages((prev) => mergeMessages(prev, [chatMessage]));
            }
        );
    }, [appointmentId]);

    const unsubscribeFromChat = useCallback(() => {
        websocketService.unsubscribe(`/topic/chat/${appointmentId}`);
        subscribed.current = false;
    }, [appointmentId]);

    const sendMessage = useCallback(
        (content: string): boolean => {
            if (!content.trim()) return false;
            return websocketService.send(`/app/chat/${appointmentId}`, {
                appointmentId,
                content: content.trim(),
            });
        },
        [appointmentId]
    );

    useEffect(() => {
        return () => {
            unsubscribeFromChat();
        };
    }, [unsubscribeFromChat]);

    return {
        messages,
        isLoading,
        sendMessage,
        subscribeToChat,
        unsubscribeFromChat,
        // Catch up on anything sent while the socket was down
        reloadHistory: loadHistory,
    };
}
