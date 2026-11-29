-- Read-only user for the consistency auditor: it may read every service's tables but change nothing.
CREATE USER auditor WITH PASSWORD 'auditor' IN ROLE pg_read_all_data;
