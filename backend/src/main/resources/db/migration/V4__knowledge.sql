create table knowledge_documents (
 id uuid primary key, owner_id uuid references users(id), created_by uuid not null references users(id),
 title varchar(180) not null, created_at timestamp with time zone default current_timestamp not null
);
create table document_chunks (
 id bigint generated always as identity primary key, document_id uuid not null references knowledge_documents(id),
 page int not null check(page>0), content text not null
);
create index knowledge_owner on knowledge_documents(owner_id);
create index knowledge_chunks on document_chunks(document_id);
