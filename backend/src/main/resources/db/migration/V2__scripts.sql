-- Video scripts written from a user's saved ideas, in the free video maker's .txt format.
CREATE TABLE scripts (
    id         uuid PRIMARY KEY,
    user_id    uuid         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    title      varchar(300) NOT NULL,
    body       text         NOT NULL,
    sources    jsonb        NOT NULL DEFAULT '[]'::jsonb, -- [{id, title}] of the ideas it was made from
    provider   varchar(32)  NOT NULL,
    model      varchar(120),
    degraded   boolean      NOT NULL DEFAULT false,
    created_at timestamptz  NOT NULL DEFAULT now(),
    updated_at timestamptz  NOT NULL DEFAULT now()
);
CREATE INDEX scripts_user_created_idx ON scripts (user_id, created_at DESC);
