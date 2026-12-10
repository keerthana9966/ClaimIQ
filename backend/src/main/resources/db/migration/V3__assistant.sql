create table chat_sessions (
 id uuid primary key, user_id uuid not null references users(id), title varchar(120) not null,
 created_at timestamp with time zone default current_timestamp not null
);
create table chat_messages (
 id bigint generated always as identity primary key, session_id uuid not null references chat_sessions(id),
 speaker varchar(20) not null, content text not null, created_at timestamp with time zone default current_timestamp not null
);
create index chat_messages_session on chat_messages(session_id,id);
