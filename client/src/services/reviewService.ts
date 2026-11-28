import api from "./api";
import type { ApiResponse, Review } from "../types";

export const reviewService = {
    async createReview(data: { appointmentId: string; rating: number; comment?: string }): Promise<Review> {
        const response = await api.post<ApiResponse<Review>>("/reviews", data);
        return response.data.data;
    },

    async getReviewForAppointment(appointmentId: string): Promise<Review | null> {
        const response = await api.get<ApiResponse<Review | null>>(`/reviews/appointment/${appointmentId}`);
        return response.data.data ?? null;
    },
};
