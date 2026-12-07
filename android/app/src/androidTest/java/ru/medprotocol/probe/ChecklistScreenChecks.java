package ru.medprotocol.probe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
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
    private static final String NEXT = "Следующий вопрос", FINISH = "Завершить осмотр";
    private static final String RECORD = "Записать ответ", STOP = "Остановить запись";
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
            require(visible(home, "Записать диалог"), "Главный экран сохраняет запись диалога");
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
        tap(checklist, NEXT);
        require(visible(checklist, SECOND), "Пустой пункт можно пропустить сразу");
        tap(checklist, "Предыдущий пункт");
        require(visible(checklist, FIRST), "Можно вернуться к первому пункту");
        tap(checklist, FINISH);
        require(visible(checklist, "Заполнение · 0%"), "Пустая сводка показывает 0%");
        for (String section : Arrays.asList("Сведения об осмотре", "Диагноз", "Особенности анамнеза",
                "Физикальное исследование", "Результаты обследований", "Оценки по шкалам",
                "Совместный осмотр при невозможности анестезиологического пособия",
                "Планируемое пособие и профилактика")) {
            require(visible(checklist, section), "В сводке есть раздел «" + section + "»");
        }
        for (String key : Arrays.asList("Температура", "ЧСС", "АД", "ЧДД", "SpO₂", "Рост", "Масса тела",
                "Класс по Mallampati", "Класс по Cormack–Lehane", "Индекс El-Ganzouri")) {
            require(editor(key) != null, "Показатель «" + key + "» имеет отдельное поле");
        }
        setText(editor(FIRST), "нет");
        setText(editor(SECOND), "Учебный осмотр");
        List<CheckBox> marks = views(checklist, CheckBox.class);
        require(marks.size() > 4, "Есть отдельные отметки применимости");
        test.runOnMainSync(() -> {
            for (int i = 4; i < marks.size(); i++) marks.get(i).setChecked(true);
        });
        require(visible(checklist, "Заполнение · 50%"), "Два ответа среди четырёх применимых дают 50%");
        test.runOnMainSync(() -> marks.get(2).setChecked(true));
        require(visible(checklist, "Заполнение · 67%"), "Исключение пустого пункта даёт 67%");
        setText(editor(SECOND), " \u00a0\t");
        require(visible(checklist, "Заполнение · 33%"), "Пробельный ответ не считается, ответ «нет» считается");
        test.runOnMainSync(() -> {
            for (CheckBox mark : marks) mark.setChecked(true);
        });
        tap(checklist, "Заполнение · —");
        tapDialog(FIRST + "\nНе применимо");
        CheckBox mark = views(checklist, CheckBox.class).get(0);
        test.runOnMainSync(() -> mark.setChecked(false));
        require("нет".equals(text(singleEditor())), "Ответ из сводки доступен при переходе из списка статусов");
        tap(checklist, FINISH);
        require(visible(checklist, "Заполнение · 100%"), "Снятие отметки возвращает заполненный пункт");
        tap(checklist, MENU);
        tap(checklist, NEW);
        tapDialog("Удалить текущий осмотр");
        tapDialog("Отмена");
        tap(checklist, "Продолжить осмотр");
        require(visible(checklist, "Заполнение · 100%"), "Отмена удаления сохраняет сводку");
        tap(checklist, MENU);
        discardAndStart();
    }

    private void recordingAndTransitions() throws Exception {
        audio.deny = true;
        tap(checklist, RECORD);
        await(() -> visible(checklist, "Нет доступа к микрофону. Ответ можно ввести вручную."));
        setText(singleEditor(), "Ручной ответ");
        tap(checklist, "Очистить ответ");
        require(text(singleEditor()).isEmpty(), "После отказа в микрофоне доступен ручной ввод");
        audio.deny = false;

        tap(checklist, RECORD);
        tap(checklist, STOP);
        audio.awaitRecognition();
        audio.complete("За тридцать минут.");
        await(() -> text(singleEditor()).equals("За тридцать минут."));
        setText(singleEditor(), "За 30 минут.");
        tap(checklist, RECORD);
        tap(checklist, NEXT);
        tap(checklist, NEXT);
        audio.awaitRecognition();
        require(visible(checklist, FIRST) && visible(checklist, WAITING), "Переход ждёт текущую запись");
        setText(singleEditor(), "За 25 минут.");
        audio.complete("Запись уточнена.");
        await(() -> visible(checklist, SECOND));
        tap(checklist, "Предыдущий пункт");
        require(text(singleEditor()).equals("За 25 минут. Запись уточнена."),
            "Вторая запись один раз дописывается к актуальной ручной правке");
        tap(checklist, NEXT);
        require(text(singleEditor()).isEmpty(), "У следующего пункта остаётся пустой ответ");

        tap(checklist, RECORD);
        tap(checklist, STOP);
        int failedFragment = audio.awaitRecognition();
        tap(checklist, NEXT);
        audio.complete(" ");
        await(() -> visible(checklist, "Повторить распознавание"));
        require(visible(checklist, SECOND), "Пустое распознавание отменяет переход до решения врача");
        tap(checklist, "Повторить распознавание");
        require(audio.awaitRecognition() == failedFragment, "Повтор работает с тем же аудиофрагментом");
        audio.fail();
        await(() -> visible(checklist, "Продолжить"));
        tap(checklist, "Продолжить");
        require(visible(checklist, "Планируемое вмешательство") && text(singleEditor()).isEmpty(),
            "Продолжение после ошибки выполняет ожидающий переход");

        tap(checklist, RECORD);
        tap(checklist, "Список пунктов");
        tapDialog(SECOND + "\nПусто");
        int procedureFragment = audio.awaitRecognition();
        require(visible(checklist, "Планируемое вмешательство") && visible(checklist, WAITING),
            "Переход из списка также ждёт запись");
        audio.fail();
        await(() -> visible(checklist, "Повторить распознавание"));
        tap(checklist, "Повторить распознавание");
        require(audio.awaitRecognition() == procedureFragment, "Успешный повтор использует тот же фрагмент");
        audio.complete("Учебное вмешательство.");
        await(() -> visible(checklist, SECOND));
        tap(checklist, NEXT);
        tap(checklist, RECORD);
        tap(checklist, STOP);
        audio.awaitRecognition();
        tap(checklist, "Предыдущий пункт");
        require(visible(checklist, "Планируемое вмешательство") && visible(checklist, WAITING),
            "Переход назад ждёт уже начатое распознавание");
        audio.complete("Время уточнено.");
        await(() -> visible(checklist, SECOND));
        tap(checklist, RECORD);
        tap(checklist, STOP);
        audio.awaitRecognition();
        tap(checklist, "Список пунктов");
        await(() -> dialogNode(SECOND + "\nПусто") != null);
        audio.complete("Уточнение.");
        tapDialog(SECOND + "\nЗаполнено");
        require(text(singleEditor()).equals("Уточнение."), "Открытый список обновляет статус после ASR");
        tap(checklist, "Очистить ответ");
        tap(checklist, RECORD);
        tap(checklist, FINISH);
        tap(checklist, FINISH);
        audio.awaitRecognition();
        require(visible(checklist, SECOND) && visible(checklist, WAITING), "Завершение ждёт запись");
        audio.complete("Плановый осмотр.");
        await(() -> editor(FIRST) != null);
        require(text(editor(SECOND)).equals("Плановый осмотр."), "Запись попала в сводку");

        tap(checklist, "Заполнение · 4%");
        tapDialog(FIRST + "\nЗаполнено");
        tap(checklist, "Очистить ответ");
        tap(checklist, RECORD);
        tap(checklist, STOP);
        audio.awaitRecognition();
        tap(checklist, FINISH);
        require(visible(checklist, WAITING), "Завершение ждёт уже начатое распознавание");
        audio.complete("За полчаса.");
        await(() -> editor(FIRST) != null);
        require(text(editor(FIRST)).equals("За полчаса."), "После очистки запись заполняет поле заново");
        setText(editor(FIRST), "За 30 мин.");
    }

    private void filesAndRecovery() throws Exception {
        reopenChecklist();
        tap(checklist, "Продолжить осмотр");
        require(text(editor(FIRST)).equals("За 30 мин."), "Неэкспортированная сводка восстановилась");
        tap(checklist, MENU);
        tap(checklist, NEW);
        withPicker(Intent.ACTION_CREATE_DOCUMENT, null, false, () -> tapDialog("Сохранить в JSON и начать новый"));
        tap(checklist, "Продолжить осмотр");
        require(text(editor(FIRST)).equals("За 30 мин."), "Отмена выбора файла сохраняет текущий сеанс");
        tap(checklist, MENU);
        tap(checklist, NEW);
        withPicker(Intent.ACTION_CREATE_DOCUMENT, directory, true, () -> tapDialog("Сохранить в JSON и начать новый"));
        await(() -> visible(checklist, "Не удалось сохранить сеанс. Выберите другой файл или папку."));
        tap(checklist, "Продолжить осмотр");
        require(text(editor(FIRST)).equals("За 30 мин."), "Ошибка записи JSON не заменяет сеанс");

        File sessionFile = new File(directory, "saved-session.json");
        tap(checklist, MENU);
        tap(checklist, NEW);
        withPicker(Intent.ACTION_CREATE_DOCUMENT, sessionFile, true, () -> tapDialog("Сохранить в JSON и начать новый"));
        await(() -> visible(checklist, FIRST) && views(checklist, EditText.class).size() == 1);
        require(text(singleEditor()).isEmpty(), "Экспорт сохраняет текущий сеанс и начинает новый");
        JSONObject saved = new JSONObject(read(sessionFile));
        JSONArray raw = saved.getJSONArray("items").getJSONObject(0).getJSONArray("transcripts");
        require(raw.length() == 3 && raw.getString(0).equals("За тридцать минут.")
                && raw.getString(1).equals("Запись уточнена.") && raw.getString(2).equals("За полчаса."),
            "В экспорт попали исходные фрагменты первой, второй и повторной записи после очистки");
        tap(checklist, NEXT);
        setText(singleEditor(), "Новый учебный ответ");
        reopenChecklist();
        tap(checklist, "Продолжить осмотр");
        require(visible(checklist, SECOND) && text(singleEditor()).equals("Новый учебный ответ"),
            "Незавершённый осмотр восстанавливает последний пункт и текст");

        tap(checklist, MENU);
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
            require(text(singleEditor()).equals("Новый учебный ответ"), "Повреждённый файл сохраняет текущий сеанс");
            tap(checklist, MENU);
        }
        withPicker(Intent.ACTION_OPEN_DOCUMENT, sessionFile, true, () -> tap(checklist, OPEN));
        await(() -> visible(checklist, "Сводка осмотра"));
        require(text(editor(FIRST)).equals("За 30 мин."), "Экспортированная сводка открывается с ручной правкой");

        File reopened = new File(directory, "reopened.json");
        withPicker(Intent.ACTION_CREATE_DOCUMENT, reopened, true, () -> tap(checklist, SAVE));
        await(() -> visible(checklist, "Сеанс сохранён."));
        JSONObject copy = new JSONObject(read(reopened));
        require(copy.getJSONArray("items").toString().equals(saved.getJSONArray("items").toString()),
            "Импорт сохраняет исходные фрагменты, правки и пропуски");

        tap(checklist, MENU);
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
        require(text(editor(FIRST)).equals("За 30 мин."), "Старый JSON не меняет текущий опрос");
        test.runOnMainSync(checklist::finish);
        test.waitForIdleSync();
        Instrumentation.ActivityMonitor openedChecklist = test.addMonitor(ChecklistActivity.class.getName(), null, false);
        try {
            withPicker(Intent.ACTION_OPEN_DOCUMENT, sessionFile, true, () -> tap(home, OPEN));
            checklist = openedChecklist.waitForActivityWithTimeout(8000);
            require(checklist != null, "JSON опроса открывается через общую кнопку на главном экране");
            await(() -> editor(FIRST) != null);
            require(text(editor(FIRST)).equals("За 30 мин."), "Общая кнопка открывает сводку из JSON опроса");
        } finally {
            test.removeMonitor(openedChecklist);
        }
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
                if (button.isEnabled() && label.contentEquals(button.getText())) return button.performClick();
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

    private EditText singleEditor() {
        List<EditText> fields = views(checklist, EditText.class);
        return fields.size() == 1 ? fields.get(0) : null;
    }

    private EditText editor(String title) {
        return onMain(() -> {
            View root = checklist.getWindow().getDecorView();
            for (TextView label : find(root, TextView.class)) {
                if (title.contentEquals(label.getText()) && label.getLabelFor() != View.NO_ID
                        && root.findViewById(label.getLabelFor()) instanceof EditText field) return field;
            }
            return null;
        });
    }

    private void setText(EditText field, String value) {
        require(field != null, "Поле ответа доступно");
        test.runOnMainSync(() -> field.setText(value));
    }

    private String text(EditText field) {
        return field == null ? "" : onMain(() -> field.getText().toString());
    }

    private <T extends View> List<T> views(Activity activity, Class<T> type) {
        return onMain(() -> find(activity.getWindow().getDecorView(), type));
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
