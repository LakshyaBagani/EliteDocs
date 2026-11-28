import axios from "axios";

/** Server error message from an API call, or the fallback. */
export function getErrorMessage(error: unknown, fallback: string): string {
    if (axios.isAxiosError<{ message?: string }>(error)) {
        return error.response?.data?.message || fallback;
    }
    return fallback;
}
