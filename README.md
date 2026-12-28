# Rebooked Backend

A Spring Boot application that serves as the backend for the Rebooked platform, a book trading and sharing marketplace.

## Technologies Used

- Java 21
- Spring Boot
- MongoDB
- Gradle
- JWT Authentication
- OpenAPI (Swagger) Documentation
- Cloudinary for Image Storage
- Gmail SMTP for Email Services

## Prerequisites

- JDK 21 or later
- MongoDB
- Gradle
- A Cloudinary account
- A Resend account with a verified sending domain (for email)

## Environment Variables

```env
BASE_URL=http://localhost:6001/api
CLIENT_URL=http://localhost:3000
CLOUDINARY_API_KEY=your_cloudinary_key
CLOUDINARY_API_SECRET=your_cloudinary_secret
CLOUDINARY_FOLDER_NAME=your_folder_name
CLOUDINARY_NAME=your_cloudinary_name
GOOGLE_CLIENT_ID=your_google_client_id
GOOGLE_CLIENT_SECRET=your_google_client_secret
JWT_EXPIRATION_TIME=3600000
MONGODB_URI=mongodb://localhost:27017/rebooked
PORT=5001
RESEND_API_KEY=re_your_resend_api_key
RESEND_FROM=Rebooked <hello@yourdomain.com>
SECRET_KEY=your_jwt_secret_key
```

Optional, for the author catalogue import (defaults in `application.properties`):

```env
# Monthly Open Library import; true in production. POST /admin/author-import works either way.
AUTHORS_IMPORT_ENABLED=false
# Where the Open Library dumps are downloaded (about 5 GB while an import runs)
AUTHORS_IMPORT_DIR=./data/imports
# Sent to Open Library and Wikidata: a client name plus a contact address
WIKIDATA_USER_AGENT=RebookedAuthorImporter/1.0 (https://your-site.example; ops@your-site.example)
```

For the assistant (API_CHANGES.md §25). Groq is tried first, then Cloudflare Workers AI; a provider without a key or a
chat model is skipped. Model names change on free tiers, so check each console for current models and limits:

```env
GROQ_API_KEY=gsk_...
GROQ_CHAT_MODEL=a-tool-calling-model          # e.g. openai/gpt-oss-120b or llama-3.3-70b-versatile
GROQ_VISION_MODEL=a-vision-model              # optional; blank = no photo reading on Groq
CF_ACCOUNT_ID=your_cloudflare_account_id
CF_API_TOKEN=your_workers_ai_token
CF_CHAT_MODEL=@cf/...                         # a Workers AI model with function calling
CF_VISION_MODEL=@cf/...                       # optional
# Optional free-tier budgets (0 = not enforced): GROQ_RPM, GROQ_RPD, GROQ_TPM, GROQ_TPD, CF_RPD
# Optional: GROQ_STREAMING=false / CF_STREAMING=false if a model's streamed tool calls misbehave
# Offline dev against local Ollama, no key needed:
# ASSISTANT_PROVIDERS=ollama  OLLAMA_CHAT_MODEL=qwen3-vl:8b
```

## Getting Started

1. Clone the repository:

```bash
git clone https://github.com/yourusername/rebooked-backend.git
cd rebooked-backend
```

2. Set up environment variables:

   - Create a copy of the environment variables listed above
   - Replace the placeholder values with your actual credentials

3. Start MongoDB:

```bash
mongod
```

4. Run the application:

```bash
./gradlew bootRun
```

The application will start on the specified PORT (default: 5001).

The admin dashboard is served by the backend at `http://localhost:5001/api/admin-dashboard/`. Gradle installs the admin frontend dependencies, builds it, and packages the generated files into the Spring Boot application.

## API Documentation

Once the application is running, you can access the Swagger UI documentation at:

```
http://localhost:5001/api/documentation
```

## Features

- User Authentication (JWT)
- Social Login (Google, Facebook)
- Email Verification
- Password Reset
- Book Management
- Category Management
- Chat System
- File Upload (Cloudinary)

## API Endpoints

### Authentication

- POST `/auth/register` - Register a new user
- POST `/auth/login` - User login
- POST `/auth/google/login` - Google login
- POST `/auth/facebook/login` - Facebook login
- GET/POST `/auth/confirm-email` - Email verification
- GET/POST `/auth/forgot-password` - Password reset

### Categories

- GET `/categories` - Get all categories
- GET `/categories/top` - Get top categories by book count

### Books

- CRUD operations for books
- Book search and filtering
- Book trading functionality

## Development

To run tests:

```bash
./gradlew test
```

To build the project:

```bash
./gradlew build
```

### Demo data (local only)

Seeds about 5,000 real books (from Open Library, with covers) plus 1,200 sellers and readers, about 3,500 authors,
sales, seller ratings, saved books, recently viewed and a week of views, so the shop, search and homepage behave
like a live marketplace:

```bash
./gradlew bootRun --args='--seed.demo=true'          # seed once (skipped if demo data already exists), then serve
./gradlew bootRun --args='--seed.demo.reset=true'    # remove all demo data; combine both flags to reseed
```

It refuses to run unless `MONGODB_URI` points at a local database (`--seed.demo.allow-remote=true` overrides that),
and only adds data: everything it creates belongs to users with `@demo.rebooked.test` emails, which is how reset finds
it. Options: `seed.demo.books` (default 5000), `seed.demo.random-seed` (default 42; the same seed gives the same data).

Logins, all with password `Demo_1234!`:

| Email | What it has |
|---|---|
| `seller@demo.rebooked.test` | The biggest shop, with sales and ratings |
| `reader@demo.rebooked.test` | Saved books, recently viewed and purchases, so `/homepage/for-you` personalises |
| `newbie@demo.rebooked.test` | No history: `/homepage/for-you` serves the global picks |

The books come from `seed/openlibrary-books.json.gz`. To rebuild it from the Open Library search API (about 2 minutes):
`python3 scripts/seed/fetch_openlibrary.py`.

## Contributing

1. Fork the repository
2. Create your feature branch (`git checkout -b feature/amazing-feature`)
3. Commit your changes (`git commit -m 'Add some amazing feature'`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

## License

This project is licensed under the MIT License - see the LICENSE file for details.
