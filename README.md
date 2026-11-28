# EliteDocs

Doctor consultation platform: find a doctor, book a slot, consult over a WebRTC video call with live chat, then the doctor writes the diagnosis and prescription and the patient can leave a review.

- `server/` – Spring Boot 3.2 (Java 21, Maven), PostgreSQL, Spring Security + JWT, STOMP over SockJS
- `client/` – React 19 + TypeScript + Vite

## Run locally

### Prerequisites

- JDK 21 (`java -version`; set `JAVA_HOME` if you have several JDKs)
- Node.js 20+
- A PostgreSQL database (a Neon project or a local Postgres)

### 1. Configure secrets

Secrets are never committed. `application.properties` only references environment variables; local values go in a git-ignored file:

```bash
cd server/src/main/resources
cp application-secret.properties.example application-secret.properties
# then edit application-secret.properties
```

| Key | Required | Notes |
| --- | --- | --- |
| `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` | yes | JDBC URL, e.g. `jdbc:postgresql://<endpoint>-pooler.<region>.aws.neon.tech/neondb?sslmode=require&channelBinding=require` |
| `JWT_SECRET` | yes | base64, at least 32 bytes: `openssl rand -base64 64` |
| `ADMIN_EMAIL`, `ADMIN_PASSWORD` | yes | the built-in admin login (not stored in the DB) |
| `CORS_ALLOWED_ORIGINS` | no | comma-separated frontend origins; defaults to `http://localhost:5173,http://localhost:5174` |
| `BREVO_API_KEY`, `MAIL_USERNAME` | no | transactional email; leave empty to disable email |
| `OPENAI_API_KEY`, `OPENAI_MODEL` | no | AI summaries of uploaded reports; model defaults to `gpt-6-luna`; empty key disables the feature |

Any key can be given as an environment variable instead; environment variables win over the file.
The schema is created on first start (`spring.jpa.hibernate.ddl-auto=update`).

### 2. Start the backend (port 8080)

```bash
cd server
./mvnw spring-boot:run
# or: ./mvnw -DskipTests package && java -jar target/server-1.0.0.jar
```

Swagger UI: http://localhost:8080/swagger-ui.html

### 3. Start the frontend

```bash
cd client
npm ci
npm run dev            # http://localhost:5173
```

The API and WebSocket URLs default to `http://localhost:8080/api` and `http://localhost:8080/ws`. To point elsewhere, copy `client/.env.example` to `client/.env.local` and set `VITE_API_URL` / `VITE_WS_URL`.

### AI summaries of medical reports

Patients upload lab reports, scans and discharge summaries (PDF, PNG, JPEG or WebP, up to 10 MB) under **Medical Reports**. Each upload is analyzed in the background with the OpenAI Responses API: the file goes in directly (PDF as `input_file`, images as `input_image`, no OCR step) and the model must answer with a strict JSON schema: plain-language summary, key findings, out-of-range values with value, reference range and flag, suggested follow-ups and a confidence level. The server validates the result, adds a fixed "not a diagnosis" disclaimer and stores it on the document with its status (`PENDING`, `DONE` or `FAILED` with the error).

- Uploads return immediately; analysis runs on a small dedicated thread pool, with a 90 s timeout and up to 3 retries with backoff on 429/5xx. Documents still pending after a restart are re-queued.
- Only the patient and doctors who have an appointment with them can see a document or its summary. Doctors see the reports in the video room (Reports tab), on the consultation page and in the patient's profile, and can re-run the analysis.
- Requests are sent with `store: false`.

### Video calls and TURN

Calls are peer-to-peer WebRTC with signaling over STOMP. Google STUN is configured by default, which is enough when both browsers can reach each other (same machine, same network, most home NATs). Users behind symmetric NAT or strict corporate firewalls need a TURN relay: set `VITE_TURN_URLS`, `VITE_TURN_USERNAME` and `VITE_TURN_CREDENTIAL` in `client/.env.local` (for example a coturn server or a hosted TURN service).

### Sign-up without email

Registration sends a 6-digit OTP by email. With `BREVO_API_KEY` unset, email is disabled: the account is created inactive, the OTP screen is shown, and the server logs `Email disabled (BREVO_API_KEY not set)`. For local testing read the code from the database:

```sql
select otp from users where email = 'you@example.com';
```

### First-time flow

1. Register a doctor and a patient (verify each with the OTP).
2. Log in as the admin and verify the doctor (Admin → Doctors).
3. As the doctor, complete the profile: specialization, fees, online availability and a weekly schedule.
4. As the patient, book an online slot; as the doctor, confirm it.
5. Doctor: Appointments → Start → Start Video Call. Patient: Appointments → Join Call.
