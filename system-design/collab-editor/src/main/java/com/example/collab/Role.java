package com.example.collab;

/** A participant's role in one document, read from doc_members when they join. */
public enum Role {
    EDITOR, COMMENTER, VIEWER;

    public boolean canEdit() {
        return this == EDITOR;
    }
}
