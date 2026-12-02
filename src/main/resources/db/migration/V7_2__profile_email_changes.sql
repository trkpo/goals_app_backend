CREATE TABLE identity.profile_email_changes (
    user_id uuid PRIMARY KEY REFERENCES identity.users (id) ON DELETE CASCADE,
    email varchar(254) NOT NULL,
    code_hash varchar(255) NOT NULL,
    expires_at timestamptz NOT NULL
);
