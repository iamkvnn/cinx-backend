-- Learning reads an AI lesson draft from assistant when an author exports it (flow ai-lesson-authoring).
INSERT INTO service_client_permission (client_id, audience, permission) VALUES ('cinx-learning-service', 'cinx-assistant-internal', 'assistant.internal.lesson-draft.read');
