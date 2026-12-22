package com.afs.controller;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UploadFileControllerSecurityTest {
    @Test
    void uploadWriterRejectsTargetsOutsideTheFixedTemporaryRoot() {
        assertThatThrownBy(() -> UploadFileController.writeToFeedFile(
                Path.of("outside.png"), new byte[]{1, 2, 3}))
                .isInstanceOf(SecurityException.class);
    }
}
