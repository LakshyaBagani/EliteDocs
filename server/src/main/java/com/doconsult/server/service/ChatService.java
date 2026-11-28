package com.doconsult.server.service;

import com.doconsult.server.dto.response.ChatMessageResponse;
import com.doconsult.server.exception.BadRequestException;
import com.doconsult.server.exception.ResourceNotFoundException;
import com.doconsult.server.model.*;
import com.doconsult.server.repository.AppointmentRepository;
import com.doconsult.server.repository.ChatMessageRepository;
import com.doconsult.server.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class ChatService {

    static final int MAX_MESSAGE_LENGTH = 2000;

    private final ChatMessageRepository chatMessageRepository;
    private final AppointmentRepository appointmentRepository;
    private final UserRepository userRepository;

    @Transactional
    public ChatMessageResponse saveMessage(UUID appointmentId, UUID senderUserId, String content) {
        Appointment appointment = appointmentRepository.findById(appointmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment", "id", appointmentId));

        User sender = userRepository.findById(senderUserId)
                .orElseThrow(() -> new ResourceNotFoundException("User", "id", senderUserId));

        boolean isDoctor = appointment.getDoctor().getUser().getId().equals(senderUserId);
        boolean isPatient = appointment.getPatient().getUser().getId().equals(senderUserId);
        if (!isDoctor && !isPatient) {
            throw new BadRequestException("You are not a participant of this appointment");
        }
        // Chat is open from confirmation until the consultation is completed or cancelled
        if (appointment.getStatus() != AppointmentStatus.CONFIRMED
                && appointment.getStatus() != AppointmentStatus.IN_PROGRESS) {
            throw new BadRequestException("Chat is closed for this consultation");
        }
        String text = content == null ? "" : content.trim();
        if (text.isEmpty()) {
            throw new BadRequestException("Message cannot be empty");
        }
        if (text.length() > MAX_MESSAGE_LENGTH) {
            throw new BadRequestException("Message is too long");
        }

        String senderName = getSenderName(sender);

        ChatMessage message = ChatMessage.builder()
                .appointment(appointment)
                .senderUserId(senderUserId)
                .senderRole(sender.getRole().name())
                .content(text)
                .messageType(MessageType.TEXT)
                .build();

        // Flush so @CreationTimestamp is populated before the message is broadcast
        message = chatMessageRepository.saveAndFlush(message);

        return mapToResponse(message, senderName);
    }

    @Transactional(readOnly = true)
    public List<ChatMessageResponse> getMessageHistory(UUID appointmentId) {
        Appointment appointment = appointmentRepository.findById(appointmentId)
                .orElseThrow(() -> new ResourceNotFoundException("Appointment", "id", appointmentId));
        // Only the appointment's doctor and patient can post, so resolve both names once
        // instead of one user lookup per message
        Map<UUID, String> names = new HashMap<>();
        names.put(appointment.getDoctor().getUser().getId(), "Dr. " + appointment.getDoctor().getFullName());
        names.put(appointment.getPatient().getUser().getId(), appointment.getPatient().getFullName());

        List<ChatMessage> messages = chatMessageRepository.findByAppointmentIdOrderByCreatedAtAsc(appointmentId);
        return messages.stream()
                .map(msg -> mapToResponse(msg, names.getOrDefault(msg.getSenderUserId(), "Unknown")))
                .collect(Collectors.toList());
    }

    private String getSenderName(User user) {
        if (user.getRole() == Role.DOCTOR && user.getDoctorProfile() != null) {
            return "Dr. " + user.getDoctorProfile().getFullName();
        } else if (user.getRole() == Role.PATIENT && user.getPatientProfile() != null) {
            return user.getPatientProfile().getFullName();
        }
        return user.getEmail();
    }

    private ChatMessageResponse mapToResponse(ChatMessage message, String senderName) {
        return ChatMessageResponse.builder()
                .id(message.getId())
                .senderUserId(message.getSenderUserId())
                .senderName(senderName)
                .senderRole(message.getSenderRole())
                .content(message.getContent())
                .messageType(message.getMessageType().name())
                .createdAt(message.getCreatedAt() != null
                        ? message.getCreatedAt().atZone(ZoneId.systemDefault()).toOffsetDateTime()
                        : null)
                .build();
    }
}
