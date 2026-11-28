import React, { useEffect, useState } from "react";
import { Pill, Star, Stethoscope, CalendarCheck } from "lucide-react";
import { toast } from "react-toastify";
import { consultationService } from "../../services/consultationService";
import { reviewService } from "../../services/reviewService";
import { getErrorMessage } from "../../utils/errorUtils";
import type { Consultation, Review } from "../../types";
import "./AppointmentSummary.css";

interface AppointmentSummaryProps {
    appointmentId: string;
    doctorName: string;
}

/** Patient view of a completed consultation: diagnosis, prescription, and a review form. */
export const AppointmentSummary: React.FC<AppointmentSummaryProps> = ({ appointmentId, doctorName }) => {
    const [loading, setLoading] = useState(true);
    const [consultation, setConsultation] = useState<Consultation | null>(null);
    const [review, setReview] = useState<Review | null>(null);
    const [rating, setRating] = useState(0);
    const [comment, setComment] = useState("");
    const [submitting, setSubmitting] = useState(false);

    useEffect(() => {
        let cancelled = false;
        Promise.all([
            consultationService.getConsultationByAppointmentId(appointmentId),
            reviewService.getReviewForAppointment(appointmentId),
        ])
            .then(([c, r]) => {
                if (cancelled) return;
                setConsultation(c);
                setReview(r);
            })
            .catch(() => toast.error("Failed to load consultation summary"))
            .finally(() => !cancelled && setLoading(false));
        return () => {
            cancelled = true;
        };
    }, [appointmentId]);

    const submitReview = async (e: React.FormEvent) => {
        e.preventDefault();
        if (rating < 1) return;
        setSubmitting(true);
        try {
            const created = await reviewService.createReview({ appointmentId, rating, comment: comment.trim() || undefined });
            setReview(created);
            toast.success("Thanks for your review!");
        } catch (error) {
            toast.error(getErrorMessage(error, "Failed to submit review"));
        } finally {
            setSubmitting(false);
        }
    };

    if (loading) return <div className="as-panel as-panel--muted">Loading summary...</div>;

    return (
        <div className="as-panel">
            {consultation ? (
                <>
                    <div className="as-section">
                        <p className="as-label"><Stethoscope size={13} /> Diagnosis</p>
                        <p className="as-text">{consultation.diagnosis}</p>
                        {consultation.notes && <p className="as-text as-text--muted">{consultation.notes}</p>}
                    </div>
                    {consultation.prescriptions?.length > 0 && (
                        <div className="as-section">
                            <p className="as-label"><Pill size={13} /> Prescription</p>
                            <ul className="as-rx">
                                {consultation.prescriptions.map((p) => (
                                    <li key={p.id} className="as-rx__item">
                                        <span className="as-rx__name">{p.medicationName}</span>
                                        <span className="as-rx__meta">
                                            {[p.dosage, p.frequency, p.duration].filter(Boolean).join(" · ")}
                                        </span>
                                        {p.instructions && <span className="as-rx__meta">{p.instructions}</span>}
                                    </li>
                                ))}
                            </ul>
                        </div>
                    )}
                    {consultation.followUpDate && (
                        <p className="as-text as-text--muted">
                            <CalendarCheck size={13} /> Follow-up on {consultation.followUpDate}
                        </p>
                    )}
                </>
            ) : (
                <p className="as-text as-text--muted">Dr. {doctorName} hasn't added a summary yet.</p>
            )}

            <div className="as-section as-review">
                <p className="as-label"><Star size={13} /> Your review</p>
                {review ? (
                    <div>
                        <div className="as-stars as-stars--static" aria-label={`${review.rating} out of 5`}>
                            {[1, 2, 3, 4, 5].map((n) => (
                                <Star key={n} size={16} className={n <= review.rating ? "as-star--on" : "as-star--off"} />
                            ))}
                        </div>
                        {review.comment && <p className="as-text">{review.comment}</p>}
                    </div>
                ) : (
                    <form onSubmit={submitReview}>
                        <div className="as-stars" role="radiogroup" aria-label="Rating">
                            {[1, 2, 3, 4, 5].map((n) => (
                                <button
                                    key={n}
                                    type="button"
                                    role="radio"
                                    aria-checked={rating === n}
                                    aria-label={`${n} star${n > 1 ? "s" : ""}`}
                                    className="as-star-btn"
                                    onClick={() => setRating(n)}
                                >
                                    <Star size={20} className={n <= rating ? "as-star--on" : "as-star--off"} />
                                </button>
                            ))}
                        </div>
                        <textarea
                            className="as-textarea"
                            rows={2}
                            maxLength={1000}
                            placeholder={`How was your consultation with Dr. ${doctorName}?`}
                            value={comment}
                            onChange={(e) => setComment(e.target.value)}
                        />
                        <button type="submit" className="as-submit" disabled={rating < 1 || submitting}>
                            {submitting ? "Submitting..." : "Submit review"}
                        </button>
                    </form>
                )}
            </div>
        </div>
    );
};
