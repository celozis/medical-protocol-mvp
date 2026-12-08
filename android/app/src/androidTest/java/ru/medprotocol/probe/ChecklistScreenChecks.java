package ru.medprotocol.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Rect;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

final class ChecklistScreenChecks {
    private static final String FIRST = "Время осмотра", SECOND = "Повод осмотра";
    private static final String WAITING = "Распознаём ответ. Подождите немного";
    private static final String NEW = "Начать новый осмотр", MENU = "К действиям с осмотром";
    private static final String NEXT = "Далее", FINISH = "Проверить ответы";
    private static final String STOP = "Остановить запись", SECTIONS = "Блоки осмотра";
    private static final String INSPECTION = "Сведения об осмотре", DIAGNOSIS = "Диагноз";
    private static final String ANAMNESIS = "Особенности анамнеза", PHYSICAL = "Физикальное исследование";
    private static final String RESULTS = "Результаты обследований", ALLERGY = "Аллергии и характер реакции";
    private static final String CLINICAL_DIAGNOSIS = "Клинический диагноз";
    private static final String ONCOLOGY = "Есть злокачественное новообразование?";
    private static final String ALLERGIES = "Были аллергии или непереносимость?";
    private static final String PHYSICAL_PERFORMED = "Физикальное исследование проведено?";
    private static final String RESULTS_PERFORMED = "Проводились обследования или медицинские вмешательства?";
    private static final String OPEN = "Открыть сеанс JSON", SAVE = "Сохранить сеанс JSON";
    private final Instrumentation test;
    private final ScriptedAudio audio = new ScriptedAudio();
    private Activity home;
    private Activity checklist;
    private File directory;

    ChecklistScreenChecks(Instrumentation test) {
        this.test = test;
    }

    void run() throws Exception {
        ProtocolApplication app = (ProtocolApplication) test.getTargetContext().getApplicationContext();
        ChecklistAudio originalAudio = app.checklistAudio;
        ChecklistStore originalStore = app.checklistStore;
        directory = Files.createTempDirectory(app.getCacheDir().toPath(), "checklist-test-").toFile();
        try {
            app.checklistAudio = audio;
            app.checklistStore = new ChecklistStore(new File(directory, "current.json"));
            home = test.startActivitySync(new Intent(app, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            tap(home, "Черновик из аудио");
            require(visible(home, "Записать диалог"), "Из режима черновика доступна запись диалога");
            tap(home, "К выбору режима");
            checklist = launchFromHome("Опрос по чек-листу", ChecklistActivity.class.getName());
            emptyAndCompleteness();
            recordingAndTransitions();
            filesAndRecovery();
        } finally {
            if (checklist != null) test.runOnMainSync(checklist::finish);
            if (home != null) test.runOnMainSync(home::finish);
            test.waitForIdleSync();
            app.checklistAudio = originalAudio;
            app.checklistStore = originalStore;
            for (File file : directory.listFiles()) Files.deleteIfExists(file.toPath());
            Files.delete(directory.toPath());
        }
    }

    private void emptyAndCompleteness() throws Exception {
        tap(checklist, NEW);
        require(editor(FIRST) != null && editor(SECOND) != null && editor("Планируемое вмешательство") != null,
            "Связанные поля доступны вместе на первом экране");
        setText(editor(FIRST), "в учебных целях");
        setText(editor(SECOND), " \u00a0\t");
        tap(checklist, SECTIONS);
        tapDialog(INSPECTION + "\n1 из 4");
        tap(checklist, NEXT);
        require(visible(checklist, "Блок 2 из 8") && editor(CLINICAL_DIAGNOSIS) != null, "Открывается блок диагноза");
        require(editor("Код TNM") == null && editor("Стадия онкологического заболевания") == null,
            "Код и стадия скрыты до ответа об онкологическом заболевании");
        choose(ONCOLOGY, "Да");
        require(editor("Код TNM") != null && editor("Стадия онкологического заболевания") != null,
            "Код и стадия доступны одновременно");
        setText(editor("Код TNM"), "Код указан в учебных данных");
        choose(ONCOLOGY, "Нет");
        require(editor("Код TNM") == null, "Отрицательный ответ сворачивает поля целиком");
        choose(ONCOLOGY, "Да");
        require(text(editor("Код TNM")).equals("Код указан в учебных данных"), "Повторно раскрытое поле сохраняет текст");
        tap(checklist, "Назад");
        require(visible(checklist, "Блок 1 из 8"), "Назад возвращает предыдущий блок");
        tap(checklist, NEXT);
        tap(checklist, NEXT);
        require(visible(checklist, ANAMNESIS), "Анамнез следует за диагнозом");
        choose(ALLERGIES, "Нет");
        require(editor(ALLERGY) == null && visible(checklist, "Аллергий и непереносимости нет"),
            "Ответ об отсутствии аллергий сразу завершает уточнение");
        choose("Есть обструктивное сонное апноэ?", "Да");
        require(editor("Обструктивное сонное апноэ") == null, "Для ответа о наличии апноэ достаточно одного выбора");
        tap(checklist, NEXT);
        choose(PHYSICAL_PERFORMED, "Нет");
        require(editor("Температура") == null && visible(checklist, "Исследование не проводилось"),
            "Один отрицательный ответ скрывает весь физикальный осмотр");
        choose(PHYSICAL_PERFORMED, "Да");
        for (String field : Arrays.asList("Температура", "ЧСС", "АД", "ЧДД", "SpO₂", "Рост", "Масса тела")) {
            require(editor(field) != null, "Показатель «" + field + "» доступен вместе с остальными");
        }
        tap(checklist, "Показать · Аускультация лёгких и сердца");
        require(editor("Аускультация лёгких") != null && editor("Аускультация сердца") != null,
            "Связанные наблюдения раскрываются вместе");
        tap(checklist, NEXT);
        choose(RESULTS_PERFORMED, "Нет");
        require(!visible(checklist, "Проводилась ЭКГ?"), "Для отсутствующих обследований достаточно одного ответа");
        choose(RESULTS_PERFORMED, "Да");
        choose("Проводилась ЭКГ?", "Нет");
        choose("Есть результаты определения группы крови, резуса или Kell?", "Да");
        require(editor("Интерпретация ЭКГ") == null && editor("Группа крови") != null
            && editor("Резус-принадлежность") != null && editor("Антиген K1 системы Kell") != null,
            "Можно раскрыть одну группу результатов и отметить отсутствие другой");
        choose(RESULTS_PERFORMED, "Нет");
        require(editor("Группа крови") == null, "Общий ответ скрывает и раскрытые группы");
        choose(RESULTS_PERFORMED, "Не указано");
        require(editor("Группа крови") != null && visible(checklist, "ЭКГ не проводилась"),
            "При сбросе общего ответа частные решения снова видны");
        tap(checklist, NEXT);
        tap(checklist, "Показать · Оценки дыхательных путей");
        for (String key : Arrays.asList("Класс по Mallampati", "Класс по Cormack–Lehane", "Индекс El-Ganzouri")) {
            require(editor(key) != null, "Шкала «" + key + "» доступна в общем блоке");
        }
        tap(checklist, NEXT);
        choose("Требуется совместный осмотр из-за невозможности анестезиологического пособия?", "Нет");
        require(editor("Оформление совместного осмотра") == null, "Совместный осмотр показывается по условию источника");
        tap(checklist, NEXT);
        choose("Назначена премедикация?", "Нет");
        require(editor("Премедикация") == null, "Отсутствующую премедикацию можно пропустить одним ответом");
        tap(checklist, FINISH);
        for (String section : Arrays.asList(INSPECTION, DIAGNOSIS, ANAMNESIS, PHYSICAL, RESULTS,
                "Оценки по шкалам", "Совместный осмотр при невозможности анестезиологического пособия",
                "Планируемое пособие и профилактика")) {
            require(visible(checklist, section), "В сводке есть раздел «" + section + "»");
        }
        tap(checklist, ANAMNESIS);
        require(visible(checklist, "Аллергий и непереносимости нет") && editor(ALLERGY) == null,
            "Сводка показывает явный ответ и убирает уточнения");
        tap(checklist, INSPECTION);
        options(SECOND, "Не применимо");
        require(!onMain(() -> editorFromView(SECOND).isEnabled()), "Из сводки можно исключить отдельное поле");
        options(SECOND, "Снять отметку «Не применимо»");
        require(onMain(() -> editorFromView(SECOND).isEnabled()), "Отметку можно снять");
        sessionMenu();
        tap(checklist, NEW);
        tapDialog("Удалить текущий осмотр");
        tapDialog("Отмена");
        tap(checklist, "Продолжить осмотр");
        require(visible(checklist, "Сводка осмотра"), "Отмена удаления сохраняет сводку");
        sessionMenu();
        discardAndStart();
    }

    private void recordingAndTransitions() throws Exception {
        audio.deny = true;
        record(FIRST);
        await(() -> visible(checklist, "Нет доступа к микрофону. Ответ можно ввести вручную."));
        setText(editor(FIRST), "Ручной ответ");
        options(FIRST, "Очистить ответ");
        require(text(editor(FIRST)).isEmpty(), "После отказа в микрофоне доступен ручной ввод");
        audio.deny = false;

        record(FIRST);
        tap(checklist, STOP);
        audio.awaitRecognition();
        audio.complete("За тридцать минут.");
        await(() -> text(editor(FIRST)).equals("За тридцать минут."));
        setText(editor(FIRST), "За 30 минут.");
        record(FIRST);
        tap(checklist, NEXT);
        tap(checklist, NEXT);
        audio.awaitRecognition();
        require(visible(checklist, INSPECTION) && visible(checklist, WAITING), "Переход ждёт текущую запись");
        setText(editor(FIRST), "За 25 минут.");
        audio.complete("Запись уточнена.");
        await(() -> visible(checklist, "Блок 2 из 8"));
        tap(checklist, "Назад");
        require(text(editor(FIRST)).equals("За 25 минут. Запись уточнена.") && text(editor(SECOND)).isEmpty(),
            "Запись дописывается только к выбранному полю и сохраняет ручную правку");
        tap(checklist, NEXT);
        record(CLINICAL_DIAGNOSIS);
        tap(checklist, STOP);
        int failedFragment = audio.awaitRecognition();
        tap(checklist, NEXT);
        audio.complete(" ");
        await(() -> visible(checklist, "Повторить распознавание"));
        require(visible(checklist, DIAGNOSIS), "Пустое распознавание оставляет текущий блок");
        tap(checklist, "Повторить распознавание");
        require(audio.awaitRecognition() == failedFragment, "Повтор работает с тем же аудиофрагментом");
        audio.fail();
        await(() -> visible(checklist, "Продолжить"));
        tap(checklist, "Продолжить");
        require(visible(checklist, ANAMNESIS), "Продолжение после ошибки выполняет ожидающий переход");

        choose(ALLERGIES, "Да");
        record(ALLERGY);
        tap(checklist, SECTIONS);
        tapDialog(INSPECTION + "\n1 из 4");
        int fragment = audio.awaitRecognition();
        require(visible(checklist, ANAMNESIS) && visible(checklist, WAITING), "Переход из списка также ждёт запись");
        audio.fail();
        await(() -> visible(checklist, "Повторить распознавание"));
        tap(checklist, "Повторить распознавание");
        require(audio.awaitRecognition() == fragment, "Успешный повтор использует тот же фрагмент");
        audio.complete("Учебная аллергическая реакция.");
        await(() -> visible(checklist, "Блок 1 из 8"));

        tap(checklist, NEXT);
        record(CLINICAL_DIAGNOSIS);
        tap(checklist, STOP);
        audio.awaitRecognition();
        tap(checklist, "Назад");
        require(visible(checklist, DIAGNOSIS) && visible(checklist, WAITING), "Назад ждёт уже начатое распознавание");
        audio.complete("Учебный диагноз.");
        await(() -> visible(checklist, "Блок 1 из 8"));
        record(SECOND);
        tap(checklist, STOP);
        audio.awaitRecognition();
        tap(checklist, SECTIONS);
        await(() -> dialogNode(INSPECTION + "\n1 из 4") != null);
        audio.complete("Первичное уточнение.");
        tapDialog(INSPECTION + "\n2 из 4");
        require(text(editor(SECOND)).equals("Первичное уточнение."), "Открытый список обновляет статус после ASR");
        options(SECOND, "Очистить ответ");
        record(SECOND);
        tap(checklist, STOP);
        audio.awaitRecognition();
        tap(checklist, FINISH);
        tap(checklist, FINISH);
        require(visible(checklist, WAITING), "Завершение ждёт начатое распознавание второго поля");
        audio.complete("Плановый осмотр.");
        openSummaryBlock(INSPECTION);
        require(text(editor(SECOND)).equals("Плановый осмотр."), "Запись попала в нужное поле сводки");
        options(FIRST, "Очистить ответ");
        sessionMenu();
        tap(checklist, "Продолжить осмотр");
        tap(checklist, ANAMNESIS);
        choose(ALLERGIES, "Нет");
        tap(checklist, PHYSICAL);
        choose(PHYSICAL_PERFORMED, "Нет");
        tap(checklist, INSPECTION);
        setText(editor(FIRST), "За 30 мин.");
    }

    private void filesAndRecovery() throws Exception {
        reopenChecklist();
        tap(checklist, "Продолжить осмотр");
        openSummaryBlock(INSPECTION);
        require(text(editor(FIRST)).equals("За 30 мин."), "Неэкспортированная сводка восстановилась");
        sessionMenu();
        tap(checklist, NEW);
        withPicker(Intent.ACTION_CREATE_DOCUMENT, null, false, () -> tapDialog("Сохранить в JSON и начать новый"));
        tap(checklist, "Продолжить осмотр");
        openSummaryBlock(INSPECTION);
        require(text(editor(FIRST)).equals("За 30 мин."), "Отмена выбора файла сохраняет текущий сеанс");
        sessionMenu();
        tap(checklist, NEW);
        withPicker(Intent.ACTION_CREATE_DOCUMENT, directory, true, () -> tapDialog("Сохранить в JSON и начать новый"));
        await(() -> visible(checklist, "Не удалось сохранить сеанс. Выберите другой файл или папку."));
        tap(checklist, "Продолжить осмотр");
        openSummaryBlock(INSPECTION);
        require(text(editor(FIRST)).equals("За 30 мин."), "Ошибка записи JSON не заменяет сеанс");

        File sessionFile = new File(directory, "saved-session.json");
        sessionMenu();
        tap(checklist, NEW);
        withPicker(Intent.ACTION_CREATE_DOCUMENT, sessionFile, true, () -> tapDialog("Сохранить в JSON и начать новый"));
        await(() -> visible(checklist, "Блок 1 из 8"));
        require(text(editor(FIRST)).isEmpty(), "Экспорт сохраняет текущий сеанс и начинает новый");
        JSONObject saved = new JSONObject(read(sessionFile));
        JSONArray raw = saved.getJSONArray("items").getJSONObject(0).getJSONArray("transcripts");
        require(raw.length() == 2 && raw.getString(0).equals("За тридцать минут.")
                && raw.getString(1).equals("Запись уточнена."), "Очистка текста оставляет исходные фрагменты в JSON");
        require(Boolean.FALSE.equals(saved.getJSONObject("decisions").get("physical-performed")),
            "Отрицательный ответ по блоку сохранён отдельно от пустых полей");
        tap(checklist, NEXT);
        setText(editor(CLINICAL_DIAGNOSIS), "Новый учебный ответ");
        reopenChecklist();
        tap(checklist, "Продолжить осмотр");
        require(visible(checklist, DIAGNOSIS) && text(editor(CLINICAL_DIAGNOSIS)).equals("Новый учебный ответ"),
            "Незавершённый осмотр восстанавливает последний блок и текст");

        sessionMenu();
        File corrupt = new File(directory, "corrupt.json");
        String versionError = new JSONObject(read(sessionFile)).put("version", 999).toString();
        String deepJson = "{\"format\":\"medical-protocol-android-checklist\",\"deep\":"
            + String.join("", Collections.nCopies(2048, "[")) + "0"
            + String.join("", Collections.nCopies(2048, "]")) + "}";
        for (String bad : Arrays.asList(read(sessionFile) + " invalid", versionError, deepJson)) {
            write(corrupt, bad);
            withPicker(Intent.ACTION_OPEN_DOCUMENT, corrupt, true, () -> tap(checklist, OPEN));
            await(() -> visible(checklist, "Не удалось открыть сеанс. Файл недоступен, повреждён или имеет неизвестный формат."));
            tap(checklist, "Продолжить осмотр");
            require(text(editor(CLINICAL_DIAGNOSIS)).equals("Новый учебный ответ"), "Повреждённый файл сохраняет текущий сеанс");
            sessionMenu();
        }
        withPicker(Intent.ACTION_OPEN_DOCUMENT, sessionFile, true, () -> tap(checklist, OPEN));
        openSummaryBlock(INSPECTION);
        require(text(editor(FIRST)).equals("За 30 мин."), "Экспортированная сводка открывается с ручной правкой");

        tap(checklist, PHYSICAL);
        require(editor("Температура") == null && visible(checklist, "Исследование не проводилось"),
            "JSON восстанавливает отрицательный ответ и скрывает поля блока");
        File reopened = new File(directory, "reopened.json");
        withPicker(Intent.ACTION_CREATE_DOCUMENT, reopened, true, () -> tap(checklist, SAVE));
        await(() -> visible(checklist, "Сеанс сохранён."));
        JSONObject copy = new JSONObject(read(reopened));
        require(copy.getJSONArray("items").toString().equals(saved.getJSONArray("items").toString()),
            "Импорт сохраняет исходные фрагменты, правки и пропуски");

        sessionMenu();
        File old = new File(directory, "legacy.json");
        write(old, "{\"format\":\"medical-protocol-android\",\"version\":1,"
            + "\"transcript\":\"Учебный диалог.\",\"text\":\"Проверенный учебный диалог.\",\"draft\":null}");
        Instrumentation.ActivityMonitor draftScreen = test.addMonitor(DraftActivity.class.getName(), null, false);
        try {
            withPicker(Intent.ACTION_OPEN_DOCUMENT, old, true, () -> tap(checklist, OPEN));
            Activity draft = draftScreen.waitForActivityWithTimeout(8000);
            require(draft != null && visible(draft, "Сеанс открыт."), "Старый JSON открывается в режиме разговора");
            test.runOnMainSync(draft::finish);
        } finally {
            test.removeMonitor(draftScreen);
        }
        checklist = launchFromHome("Опрос по чек-листу", ChecklistActivity.class.getName());
        tap(checklist, "Продолжить осмотр");
        openSummaryBlock(INSPECTION);
        require(text(editor(FIRST)).equals("За 30 мин."), "Старый JSON не меняет текущий опрос");
        sessionMenu();
        File previousChecklist = new File(directory, "checklist-v1.json");
        JSONObject v1 = new JSONObject(read(sessionFile)).put("version", 1)
            .put("resume", new JSONObject().put("item", "temperature").put("summary", false));
        v1.remove("decisions");
        JSONArray originalItems = v1.getJSONArray("items");
        for (int i = 0; i < originalItems.length(); i++) {
            JSONObject item = originalItems.getJSONObject(i);
            if (item.getString("id").equals("temperature")) item.put("text", "Учебное измерение");
        }
        write(previousChecklist, v1.toString());
        withPicker(Intent.ACTION_OPEN_DOCUMENT, previousChecklist, true, () -> tap(checklist, OPEN));
        await(() -> editor("Температура") != null);
        require(text(editor("Температура")).equals("Учебное измерение")
                && visible(checklist, "Блок 4 из 8"),
            "Сеанс старого опроса сохраняет результат и открывает нужный блок");
        test.runOnMainSync(checklist::finish);
        test.waitForIdleSync();
        Instrumentation.ActivityMonitor openedChecklist = test.addMonitor(ChecklistActivity.class.getName(), null, false);
        try {
            withPicker(Intent.ACTION_OPEN_DOCUMENT, sessionFile, true, () -> tap(home, "Открыть сохранённый сеанс"));
            checklist = openedChecklist.waitForActivityWithTimeout(8000);
            require(checklist != null, "JSON опроса открывается через общую кнопку на главном экране");
            openSummaryBlock(INSPECTION);
            require(text(editor(FIRST)).equals("За 30 мин."), "Общая кнопка открывает сводку из JSON опроса");
        } finally {
            test.removeMonitor(openedChecklist);
        }
    }

    private void choose(String question, String value) {
        String selection = question + " " + value;
        tap(checklist, selection);
        List<String> checked = onMain(() -> find(checklist.getWindow().getDecorView(), RadioButton.class).stream()
            .filter(choice -> choice.isChecked() && choice.getContentDescription().toString().startsWith(question + " "))
            .map(choice -> choice.getContentDescription().toString()).collect(java.util.stream.Collectors.toList()));
        require(checked.equals(Collections.singletonList(selection)),
            "Видимый ответ соответствует выбранному для вопроса «" + question + "»");
    }

    private void sessionMenu() {
        if (visible(checklist, "Действия с осмотром")) tap(checklist, "Действия с осмотром");
        tap(checklist, MENU);
    }

    private void record(String field) { tap(checklist, "Диктовать: " + field); }

    private void options(String field, String action) {
        tap(checklist, "Действия с полем «" + field + "»");
        tapDialog(action);
    }

    private void openSummaryBlock(String title) {
        await(() -> visible(checklist, "Сводка осмотра"));
        tap(checklist, title);
    }

    private void discardAndStart() {
        tap(checklist, NEW);
        tapDialog("Удалить текущий осмотр");
        tapDialog("Удалить и начать новый");
    }

    private Activity launchFromHome(String button, String screenName) {
        Instrumentation.ActivityMonitor screen = test.addMonitor(screenName, null, false);
        try {
            tap(home, button);
            Activity activity = screen.waitForActivityWithTimeout(8000);
            require(activity != null, "Открывается экран «" + button + "»");
            test.waitForIdleSync();
            return activity;
        } finally {
            test.removeMonitor(screen);
        }
    }

    private void reopenChecklist() {
        test.runOnMainSync(checklist::finish);
        test.waitForIdleSync();
        checklist = launchFromHome("Опрос по чек-листу", ChecklistActivity.class.getName());
    }

    private void withPicker(String action, File file, boolean confirmed, Runnable tap) throws Exception {
        Intent data = file == null ? null : new Intent().setData(Uri.fromFile(file));
        var result = new Instrumentation.ActivityResult(confirmed ? Activity.RESULT_OK : Activity.RESULT_CANCELED, data);
        IntentFilter filter = new IntentFilter(action);
        filter.addCategory(Intent.CATEGORY_OPENABLE);
        filter.addDataType("application/json");
        var monitor = test.addMonitor(filter, result, true);
        try {
            tap.run();
            test.waitForIdleSync();
            require(monitor.getHits() == 1, "Открывается системный выбор JSON");
        } finally {
            test.removeMonitor(monitor);
        }
    }

    private void tap(Activity activity, String label) {
        await(() -> onMain(() -> {
            for (Button button : find(activity.getWindow().getDecorView(), Button.class)) {
                if (button.isEnabled() && (label.contentEquals(button.getText())
                        || button.getText().toString().startsWith(label + "\n")
                        || label.equals(NEXT) && button.getId() == R.id.checklist_next_block
                        || button.getContentDescription() != null && label.contentEquals(button.getContentDescription()))) {
                    button.requestRectangleOnScreen(new Rect(0, 0, button.getWidth(), button.getHeight()), true);
                    button.performClick();
                    return true;
                }
            }
            return false;
        }), "Доступно действие «" + label + "»");
        test.waitForIdleSync();
    }

    private void tapDialog(String label) {
        await(() -> {
            AccessibilityNodeInfo node = dialogNode(label);
            if (node == null) return false;
            if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            AccessibilityNodeInfo parent = node.getParent();
            return parent != null && parent.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        }, "Доступно действие диалога «" + label + "»");
        test.waitForIdleSync();
    }

    private AccessibilityNodeInfo dialogNode(String label) {
        AccessibilityNodeInfo root = test.getUiAutomation().getRootInActiveWindow();
        if (root == null) return null;
        for (AccessibilityNodeInfo node : root.findAccessibilityNodeInfosByText(label)) {
            if (node.getText() != null && label.equalsIgnoreCase(node.getText().toString())) return node;
        }
        return null;
    }

    private boolean visible(Activity activity, String label) {
        return onMain(() -> find(activity.getWindow().getDecorView(), TextView.class).stream()
            .anyMatch(view -> label.contentEquals(view.getText())));
    }

    private EditText editor(String title) { return onMain(() -> editorFromView(title)); }

    private EditText editorFromView(String title) {
        View root = checklist.getWindow().getDecorView();
        for (TextView label : find(root, TextView.class)) {
            if (title.contentEquals(label.getText()) && label.getLabelFor() != View.NO_ID
                    && root.findViewById(label.getLabelFor()) instanceof EditText field) return field;
        }
        return null;
    }

    private void setText(EditText field, String value) {
        require(field != null, "Поле ответа доступно");
        test.runOnMainSync(() -> field.setText(value));
    }

    private String text(EditText field) {
        return field == null ? "" : onMain(() -> field.getText().toString());
    }

    private static <T extends View> List<T> find(View root, Class<T> type) {
        List<T> matches = new ArrayList<>();
        collect(root, type, matches);
        return matches;
    }

    private static <T extends View> void collect(View view, Class<T> type, List<T> matches) {
        if (!view.isShown()) return;
        if (type.isInstance(view)) matches.add(type.cast(view));
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) collect(group.getChildAt(i), type, matches);
        }
    }

    private <T> T onMain(java.util.function.Supplier<T> action) {
        AtomicReference<T> result = new AtomicReference<>();
        test.runOnMainSync(() -> result.set(action.get()));
        return result.get();
    }

    private void await(java.util.function.BooleanSupplier condition) { await(condition, "Ожидаемое состояние экрана"); }

    private void await(java.util.function.BooleanSupplier condition, String reason) {
        long deadline = SystemClock.uptimeMillis() + 8000;
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition.getAsBoolean()) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError(reason);
    }

    private static String read(File file) throws IOException {
        return new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
    }

    private static void write(File file, String text) throws IOException {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }

    private static final class ScriptedAudio implements ChecklistAudio {
        private record Result(String text, boolean error) {}
        private final BlockingQueue<Integer> fragments = new ArrayBlockingQueue<>(1);
        private final BlockingQueue<Result> results = new ArrayBlockingQueue<>(1);
        private int recordings;
        boolean deny;

        @Override public boolean needsPermission() { return false; }

        @Override public Recording start() {
            if (deny) throw new SecurityException("Test microphone unavailable");
            int fragment = ++recordings;
            CountDownLatch stopped = new CountDownLatch(1);
            return new Recording() {
                @Override public void capture(File file, IntConsumer elapsed) throws Exception {
                    if (!stopped.await(15, TimeUnit.SECONDS)) throw new IOException("Test recording did not stop");
                    write(file, Integer.toString(fragment));
                }

                @Override public void stop() { stopped.countDown(); }
            };
        }

        @Override public String recognize(File file) throws Exception {
            fragments.put(Integer.parseInt(read(file)));
            Result result = results.poll(15, TimeUnit.SECONDS);
            if (result == null || result.error()) throw new IOException("Test recognition error");
            return result.text();
        }

        int awaitRecognition() throws InterruptedException {
            Integer fragment = fragments.poll(8, TimeUnit.SECONDS);
            require(fragment != null, "Запись поступила на распознавание");
            return fragment;
        }

        void complete(String transcript) { results.add(new Result(transcript, false)); }
        void fail() { results.add(new Result("", true)); }
    }
}
