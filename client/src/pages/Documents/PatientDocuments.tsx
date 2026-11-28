import React from "react";
import { Link } from "react-router-dom";
import { FileText, ClipboardList } from "lucide-react";
import { MedicalReports } from "../../components/MedicalReports/MedicalReports";
import "../Appointments/PatientAppointments.css";
import "./PatientDocuments.css";

/** Patient's medical reports: upload, AI summaries, and what their doctors can see. */
export const PatientDocuments: React.FC = () => (
    <div className="pa-page">
        <div className="pa-container pd-docs">
            <div className="pa-header animate-fade-in">
                <div className="pa-header__row">
                    <div>
                        <h1 className="pa-header__title">
                            <FileText size={28} className="pa-header__icon" />
                            Medical Reports
                        </h1>
                        <p className="pa-header__subtitle">
                            Upload lab reports and scans. You get a plain-language AI summary, and your doctors see
                            them before your consultation.
                        </p>
                    </div>
                    <Link to="/patient/appointments" className="pa-book-btn">
                        <ClipboardList size={16} />
                        Appointments
                    </Link>
                </div>
            </div>
            <MedicalReports source={{ kind: "mine" }} canUpload canDelete />
        </div>
    </div>
);
