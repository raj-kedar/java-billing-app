# Java Billing App – Docker, CI/CD & Google Cloud Run (GUI-only)

A small billing / invoice web app written in **plain Java 21**. It uses only the JDK:
the built-in `com.sun.net.httpserver` server, with **no Spring, no Maven and no external libraries**.

- Clean responsive UI: summary cards (bills, total sales, average bill), add/remove item rows, live total preview, bill search
- Create a bill: customer, phone, any number of items (qty × price), discount %, GST %
- Auto-calculates subtotal → discount → taxable amount → GST → grand total
- Lists all bills with total sales, a printable invoice page, and delete
- `GET /health` health check, `GET /api/bills` JSON list
- Compiled jar ≈ 14 KB, starts in well under a second, fits easily in 512 MiB

> **Limitation (on purpose for the first deployment):** bills are stored **in memory**.
> They are lost when the Cloud Run instance restarts or scales to zero.
> A later improvement is to add a managed database (e.g. Firestore in Native mode, which has a free tier).

---

## Project structure

```
java-billing-app/
├── src/main/java/billing/
│   ├── App.java              # HTTP server, routes, HTML/CSS/JS UI, reads PORT env var
│   └── BillingService.java   # Bill + LineItem models and all calculations
├── src/test/java/billing/
│   └── BillingServiceTest.java  # plain-Java tests (maths, validation, HTTP smoke test)
├── Dockerfile                # 2-stage: compile + test on JDK → run on small JRE
├── cloudbuild.yaml           # build → push to Artifact Registry → deploy to Cloud Run
├── .dockerignore
└── .gitignore
```

## Architecture

| Stage | AWS (original tutorial) | Google Cloud (this project) | What happens |
|---|---|---|---|
| Source | GitHub | GitHub | You commit code from the GitHub website or IntelliJ |
| Build | EC2 (a VM you manage) | **Cloud Build** (managed, no VM) | Trigger fires on push, Cloud Build runs `cloudbuild.yaml` |
| Container | Docker | Docker (inside Cloud Build) | The Dockerfile compiles, **runs tests**, packages the jar |
| Registry | ECR | **Artifact Registry** | The image is stored in `asia-south1-docker.pkg.dev/...` |
| Run | ECS | **Cloud Run** (serverless) | A new **revision** is deployed with a public HTTPS URL |
| Logs/metrics | CloudWatch | **Cloud Logging & Monitoring** | `System.out` lines and request metrics show up automatically |
| Access | IAM | **Google Cloud IAM** | Service accounts, no keys stored in GitHub |

Cloud Build is not a VM like EC2: it is a managed build service that spins up a build worker per build.
Cloud Run is not an ECS cluster clone either: there are no clusters or tasks to manage, and it scales by requests.

## Pipeline

```
git push → Cloud Build trigger → docker build (javac + tests) → push to Artifact Registry
        → gcloud run deploy (runs inside Cloud Build) → new Cloud Run revision → public URL
```

If any test fails, the Docker build fails and nothing is pushed or deployed.

## Recommended Cloud Run settings

| Setting | Value |
|---|---|
| Service name | `billing-app` |
| Region | `asia-south1` (Mumbai) |
| Container port | `8080` |
| CPU / Memory | 1 vCPU / 512 MiB |
| Min / Max instances | 0 / 1 |
| Billing | Request-based |
| Authentication | Allow public access (demo only; anyone with the URL can create and delete bills) |

## GUI-only deployment overview

1. **GitHub:** create a new repository and upload these files (*Add file → Upload files*), keeping the folder structure.
2. **Google Cloud Console:** create a project, link billing, and set a **budget alert** (*Billing → Budgets & alerts*).
3. **Enable APIs** (*APIs & Services → Library*): Cloud Run Admin API, Artifact Registry API, Cloud Build API.
4. **Artifact Registry → Create repository:** name `billing-repo`, format Docker, region `asia-south1`.
5. **IAM:** find the service account your build trigger will use (new projects often default to the *Compute Engine default service account*; it is shown in the trigger form). Give it the roles *Cloud Run Admin*, *Service Account User*, *Artifact Registry Writer* and *Logs Writer*.
6. **Cloud Build → Triggers → Connect repository** (GitHub App), then **Create trigger**: event "Push to a branch", branch `^main$`, config "Cloud Build configuration file", path `cloudbuild.yaml`.
7. Run the trigger once, then in **Cloud Run → billing-app → Security** set *Allow public access* (only needed the first time).
8. Edit any file on GitHub and commit. A new build appears in **Cloud Build → History**, then a new revision appears in **Cloud Run → Revisions**.

> Simplest GUI alternative: *Cloud Run → Create service → Continuously deploy from a repository*.
> The console creates the Cloud Build trigger for you and builds with the Dockerfile.

## Where to look when something breaks

| Problem | Where to look |
|---|---|
| Compile error / failed test | Cloud Build → History → build → *build* step log |
| Push failure / permission denied | Check the IAM roles in step 5 and the repo name/region in `cloudbuild.yaml` |
| Deploy failure | *deploy* step log; usually a missing *Cloud Run Admin* or *Service Account User* role |
| Container failed to start | Cloud Run → Logs; check the port is **8080** and the app logged `listening on port` |
| 403 when opening the URL | Public access is not enabled (step 7) |

## Cost notes

Cloud Run, Cloud Build and Artifact Registry each have free monthly allowances, but they have limits and **zero cost is not guaranteed**.
Check current limits on the official pricing pages. Keep max instances at 1, delete old images in Artifact Registry,
and when you are done delete the Cloud Run service, the Artifact Registry repo and the trigger
(or shut down the whole project in *IAM & Admin → Settings*).

## Running locally in IntelliJ (no terminal)

Open the folder in IntelliJ, mark `src/main/java` as *Sources Root* and `src/test/java` as *Test Sources Root*,
then right-click `App.java` → **Run 'App.main()'** and open <http://localhost:8080>.
To run the tests, right-click `BillingServiceTest.java` → **Run**.
