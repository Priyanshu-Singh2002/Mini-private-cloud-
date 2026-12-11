# ☁️ Mini Private Cloud
### Distributed Storage, Computing and Resource Management Platform

A college-level private cloud platform developed using **Java, Spring Boot, React, and MySQL**. The system provides secure file storage, storage quota management, priority-based computational job scheduling, concurrent job execution, and administrative monitoring.

The project demonstrates core cloud computing concepts and Advanced Java programming through a practical, modular application.

---

## 📌 Project Overview

Mini Private Cloud is designed to provide users with a private environment where they can securely store files and execute computational tasks.

The platform provides two major services:

- **Distributed Storage Management:** Users can upload, download, and manage private files while the system enforces individual storage quotas.
- **Computing and Resource Management:** Users can submit computational jobs that are processed through a priority-based job queue and a controlled worker execution system.

An administrator manages user registrations, account approvals, storage quotas, and system activity through an administrative dashboard.

---

## ✨ Key Features

### 🔐 Authentication and Authorization
- User registration with personal details and access reason.
- Administrator approval and rejection of registration requests.
- Unique user ID generation (`MC-XXXXXXXX`).
- Secure login using user ID and password.
- JWT-based authentication.
- Role-based access control for users and administrators.
- Email notification for account approval.

### 📁 Private File Storage
- Upload files to private cloud storage.
- Download previously uploaded files.
- Delete stored files.
- Store file metadata in MySQL.
- Store actual file content on the local file system.
- User-specific file access and ownership management.

### 💾 Storage Quota Management
- Individual storage quotas for users.
- Track used and available storage.
- Validate storage availability before uploads.
- Prevent users from exceeding their allocated storage.
- Administrative storage quota management.

### ⚙️ Computing and Job Management
- Submit computational jobs through the application.
- Job types and parameters managed by the backend.
- Priority-based job scheduling.
- Support for HIGH, MEDIUM, and LOW priority levels.
- Job queue and worker management.
- Concurrent execution using Java `ExecutorService`.
- Track job status and execution results.
- Handle successful and failed job execution.
- Existing text/CSV statistics and batch-sum jobs.
- Student note summaries and rule-based flashcard generation from TXT, MD, DOC, DOCX, and text-based PDFs.
- Student expense analysis for CSV files, including categorized and monthly totals.
- Ordered image-to-A4-PDF conversion and private-cloud PDF merging.
- Generated PDF files saved to the owner's cloud storage under their storage quota.

### 📊 Dashboard and Administration
- Separate user and administrator dashboards.
- User file and storage information.
- Administrative user management.
- Registration approval and rejection.
- Storage quota management.
- Audit history monitoring.

### 📝 Audit Logging
- Record important application activities.
- Track successful and failed operations.
- Maintain user and administrative activity history.
- Filter and paginate audit records.
- Export audit history as CSV.

---

## 🛠️ Technology Stack

| Technology | Purpose |
|---|---|
| Java 25 | Backend programming language |
| Spring Boot 4.1.1 | Backend application framework |
| Spring Security | Authentication and authorization |
| JWT | Token-based authentication |
| Spring Data JPA | Database persistence |
| Hibernate | Object-relational mapping |
| MySQL 8.0 | Relational database |
| Maven | Backend dependency and build management |
| React 19 | Frontend development |
| Vite 8 | Frontend development and build tool |
| JavaScript | Frontend programming |
| HTML5 & CSS3 | User interface |
| Git & GitHub | Version control and collaboration |

---

## 🏗️ System Architecture

The application follows a modular monolithic architecture with a separate React frontend and Spring Boot backend.

```text
                    USERS / ADMIN
                         |
                         |
                 React 19 + Vite
                  Frontend Layer
                         |
                         |
                    REST APIs
                         |
                         |
              Spring Boot Backend
                         |
       +-----------------+------------------+
       |                 |                  |
       v                 v                  v
  Security Layer    Controller Layer    Job Management
   JWT / Roles           |                  |
       |                 v                  v
       |             Service Layer     Job Queue
       |                 |                  |
       |                 v                  v
       |           Repository Layer    ExecutorService
       |                 |                  |
       +-----------------+------------------+
                         |
                  +------+------+
                  |             |
                  v             v
                MySQL       Local Storage
              Database      File System
```

### Architecture Components

- **Frontend:** Provides the user interface and communicates with backend REST APIs.
- **Controller Layer:** Handles incoming HTTP requests.
- **Service Layer:** Contains business logic and application operations.
- **Repository Layer:** Handles database operations through Spring Data JPA.
- **Security Layer:** Protects endpoints using Spring Security and JWT.
- **Job Management:** Handles job submission, queueing, scheduling, and execution.
- **MySQL:** Stores structured application data.
- **Local Storage:** Stores uploaded file contents.

---

## 🗄️ Database Design

The project uses MySQL as its relational database.

**Database Name:**

```sql
minicloud_db
```

### Main Entities

| Entity | Description |
|---|---|
| `AppUser` | Stores user account and identity information. |
| `StoredFile` | Stores uploaded file metadata and ownership information. |
| `ComputeJob` | Stores computational job information, priority, status, and related data. |
| `AuditLog` | Stores records of important user and system activities. |

The actual file contents are stored in the local storage directory, while their metadata is maintained in the database.

---

## ⚙️ Job Processing Workflow

The computing module demonstrates concurrent task processing and priority-based scheduling.

```text
        User Submits Job
                |
                v
          Job Validation
                |
                v
          Job Creation
                |
                v
         Priority Queue
                |
                v
       Job Dispatch Scheduler
                |
                v
         ExecutorService
                |
                v
          Worker Thread
                |
                v
        Job Execution
                |
          +-----+-----+
          |           |
          v           v
       Success      Failure
          |           |
          v           v
      COMPLETED     FAILED
```

### Java Concurrency Concepts Used

- Multithreading
- ExecutorService
- Worker thread management
- Job queues
- Priority scheduling
- Concurrent task execution

These concepts help demonstrate how a computing platform can manage multiple submitted tasks using controlled execution resources.

---

## 📂 Project Structure

The project contains a Spring Boot backend and a React frontend.

```text
mini-cloud/
│
├── backend/
│   └── src/
│       └── main/
│           └── java/
│               └── com/minicloud/
│
├── frontend/
│   ├── public/
│   ├── src/
│   │   ├── api/
│   │   ├── pages/
│   │   └── ...
│   ├── package.json
│   └── vite.config.js
│
├── storage/
│
├── pom.xml
├── mvnw
├── mvnw.cmd
└── README.md
```

*Note: This is a simplified logical overview. Refer to the repository for the complete current directory structure.*

---

## 🚀 Getting Started

Follow these instructions to run the project locally.

### 1. Prerequisites

Install the following software:

- Java Development Kit (JDK 25)
- MySQL Server 8.0 or compatible version
- Node.js and npm
- Git
- Visual Studio Code or another suitable IDE

### 2. Clone the Repository

```bash
git clone https://github.com/Priyanshu-Singh2002/Mini-private-cloud-.git
```

Navigate into the project directory:

```bash
cd mini-cloud
```

### 3. Configure the Database

1. Start your MySQL server.
2. Open MySQL Workbench.
3. Create the project database:

```sql
CREATE DATABASE minicloud_db;
```

4. Configure the database connection in the backend application configuration.
5. Provide your own MySQL username and password.

**Important:** Never commit database passwords, JWT secrets, email credentials, or other private configuration values to GitHub.

### 4. Run the Spring Boot Backend

Open a terminal in the backend/project root directory.

On Windows:

```bash
.\mvnw.cmd spring-boot:run
```

Alternatively, build and test the backend:

```bash
.\mvnw.cmd clean test
```

### 5. Run the React Frontend

Open another terminal:

```bash
cd frontend
```

Install dependencies:

```bash
npm install
```

Start the development server:

```bash
npm run dev
```

Open the local URL displayed by Vite in your browser.

---

## 🔒 Security Considerations

The project incorporates security-related application features, including:

- JWT-based API authentication.
- Role-based authorization.
- User-specific file access.
- Administrator-controlled account approval.
- Storage quota validation.
- Audit logging of important activities.

For deployment, configure secure secrets, HTTPS, database permissions, and appropriate file-storage access controls.

---

## 🧪 Testing

The backend uses Spring Boot testing and Mockito-based unit testing.

Run backend tests:

```bash
.\mvnw.cmd clean test
```

Build the frontend:

```bash
cd frontend
npm run build
```

Testing should cover authentication, authorization, file operations, quota enforcement, job processing, and administrative functionality.

---

## 🔮 Future Enhancements

Potential future improvements include:

- **OCR (Image to Text):** Extract text from uploaded images.
- **Automatic Session Timeout:** Automatically expire inactive user sessions.
- **Cloud File Editor:** Edit supported text and source-code files directly from the dashboard.
- **Resource Monitoring:** Improve monitoring of worker activity and computational resources.
- **Advanced Job Scheduling:** Extend scheduling and resource allocation capabilities.
- **Cloud Deployment:** Deploy the application to a suitable cloud infrastructure.
- **Scalable Storage:** Explore external or distributed storage solutions.

These are proposed enhancements and should not be considered completed features until implemented and tested.

---

## 🎯 Learning Outcomes

Through this project, the following concepts are demonstrated:

- Java application development.
- Spring Boot architecture and REST API development.
- Authentication and authorization using Spring Security and JWT.
- Database integration using MySQL and Spring Data JPA.
- File handling and storage management.
- Multithreading and concurrent programming.
- ExecutorService and worker thread management.
- Priority-based job scheduling.
- Resource and quota management.
- Audit logging and application monitoring.
- React frontend and backend integration.
- Unit testing and version control using Git.

---

## 🎓 Project Information

| Detail | Information |
|---|---|
| Project Name | Mini Private Cloud |
| Project Type | Advanced Java Programming – PBL |
| Project Domain | Cloud Computing / Distributed Systems |
| Backend | Java + Spring Boot |
| Frontend | React + Vite |
| Database | MySQL |
| Repository | [Mini-private-cloud-](https://github.com/Priyanshu-Singh2002/Mini-private-cloud-.git) |

---

## 👨‍💻 Author

**Developed as an academic project to demonstrate Advanced Java Programming, cloud computing concepts, distributed storage, concurrent computing, and resource management.**

---

⭐ If you find this project interesting, consider giving the repository a star!

