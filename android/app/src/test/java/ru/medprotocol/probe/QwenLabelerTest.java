package ru.medprotocol.probe;

import org.junit.Test;

import java.io.IOException;
import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public final class QwenLabelerTest {
    private QwenLabeler withResponse(String body, boolean finished) {
        return new QwenLabeler("Учебный промпт", "root ::= \"test\"", Collections.singleton("complaints"),
            (prompt, text, grammar, progress) -> new QwenLabeler.Output(body, 20, 30, 40, 50, 60, 70, finished));
    }

    @Test public void responseTruncatedAtTokenLimitIsNotPresentedAsFinished() {
        QwenLabeler labeler = withResponse("{\"items\":[]}", false);

        IOException error = assertThrows(IOException.class, () -> labeler.label("Учебный текст", stage -> {}));

        assertEquals("Модель не завершила разметку. Попробуйте более короткий текст.", error.getMessage());
    }

    @Test public void finishedResponseWithUnknownFieldIsRejected() {
        QwenLabeler labeler = withResponse("{\"items\":[{\"field\":\"unknown\",\"question\":\"\",\"answer\":\"Текст\"}]}", true);

        IOException error = assertThrows(IOException.class, () -> labeler.label("Учебный текст", stage -> {}));

        assertEquals("Не удалось прочитать разметку локальной модели.", error.getMessage());
    }
}
