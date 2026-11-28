import api from "./api";
import type { ApiResponse, MedicalDocument } from "../types";

export type DocumentSource =
    | { kind: "mine" }
    | { kind: "appointment"; appointmentId: string }
    | { kind: "patient"; patientId: string };

export const DOCUMENT_TYPES: { value: string; label: string }[] = [
    { value: "LAB_REPORT", label: "Lab report" },
    { value: "IMAGING", label: "Imaging report" },
    { value: "PRESCRIPTION", label: "Prescription" },
    { value: "DISCHARGE_SUMMARY", label: "Discharge summary" },
    { value: "OTHER", label: "Other" },
];

export const documentService = {
    async list(source: DocumentSource): Promise<MedicalDocument[]> {
        const url =
            source.kind === "mine"
                ? "/documents/me"
                : source.kind === "appointment"
                ? `/documents/appointment/${source.appointmentId}`
                : `/documents/patient/${source.patientId}`;
        const response = await api.get<ApiResponse<MedicalDocument[]>>(url);
        return response.data.data;
    },

    async upload(file: File, documentType: string, description?: string): Promise<MedicalDocument> {
        const form = new FormData();
        form.append("file", file);
        form.append("documentType", documentType);
        if (description) form.append("description", description);
        const response = await api.post<ApiResponse<MedicalDocument>>("/documents", form, {
            headers: { "Content-Type": "multipart/form-data" },
        });
        return response.data.data;
    },

    async get(id: string): Promise<MedicalDocument> {
        const response = await api.get<ApiResponse<MedicalDocument>>(`/documents/${id}`);
        return response.data.data;
    },

    async analyze(id: string): Promise<MedicalDocument> {
        const response = await api.post<ApiResponse<MedicalDocument>>(`/documents/${id}/analyze`);
        return response.data.data;
    },

    async remove(id: string): Promise<void> {
        await api.delete(`/documents/${id}`);
    },

    async fileBlob(id: string): Promise<Blob> {
        const response = await api.get(`/documents/${id}/file`, { responseType: "blob" });
        return response.data as Blob;
    },
};
