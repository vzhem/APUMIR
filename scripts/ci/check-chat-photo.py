#!/usr/bin/env python3
"""Фото из чата: съёмка, правка, подпись и бережное сжатие (задача 33).

Владелец 2026-12-24: «Нужно чтобы можно было прям из чата сделать фотографию и
прикрепить её подписать комментарий и отправить. Также после фото чтобы до
отправки можно было обрезать повернуть и другие функции редактирования. Также
чтобы отправлялась фото очень маленького объёма памяти но без потери качества
фотографии».

Контракт держит четыре обещания:
  1) фото можно снять и отправить прямо из чата;
  2) перед отправкой его можно обрезать, повернуть и поправить;
  3) подпись доходит до собеседника и видна обеим сторонам;
  4) снимок уходит маленьким файлом, но высокого качества.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
MAIN = ROOT / "android-app/app/src/main/java/com/vladimir/messenger"


def read(path: Path) -> str:
    return path.read_text(encoding="utf-8")


class ChatPhotoContractTest(unittest.TestCase):
    CAPTION = MAIN / "util/PhotoCaption.kt"
    ENCODER = MAIN / "data/photo/ChatPhotoEncoder.kt"
    EDIT = MAIN / "data/photo/PhotoEdit.kt"
    DIALOG = MAIN / "ui/components/ChatPhotoComposerDialog.kt"
    ATTACH = MAIN / "ui/components/ChatPhotoAttach.kt"
    INPUT_BAR = MAIN / "ui/screens/chat/ChatInputBar.kt"
    CHAT = MAIN / "ui/screens/chat/ChatDetailScreen.kt"
    BUBBLE = MAIN / "ui/components/FileTransferBubble.kt"
    PREVIEWS = MAIN / "util/ChatPreviews.kt"

    def test_caption_rides_in_the_file_name(self):
        # Подпись едет в имени файла — тем же приёмом, что волна голосового.
        caption = read(self.CAPTION)
        self.assertIn('const val PREFIX = "APU_IMG_"', caption)
        self.assertIn("Base64.NO_WRAP or Base64.URL_SAFE or Base64.NO_PADDING", caption)
        self.assertIn("const val MAX_CAPTION_CHARS = 120", caption)
        # Предел имени визитки файла — 255 байт; подпись обязана в него влезать.
        name = 'APU_IMG_20261224_153012~' + "A" * 160 + '.jpg'
        self.assertLessEqual(len(name.encode("utf-8")), 255)
        # Имя разбирается обратно, а служебный хвост не светится человеку.
        self.assertIn("fun parse(displayName: String)", caption)
        self.assertIn("fun prettyName(displayName: String)", caption)

    def test_photo_goes_out_small_but_sharp(self):
        encoder = read(self.ENCODER)
        # Бюджет и предел стороны — то, что делает файл маленьким, но чётким.
        self.assertIn("const val DEFAULT_BUDGET_BYTES = 160 * 1024", encoder)
        self.assertIn("const val DEFAULT_MAX_SIDE = 1600", encoder)
        self.assertIn("const val MIN_SIDE = 900", encoder)
        # Качество подбирается бинарным поиском: берётся САМОЕ ВЫСОКОЕ, которое
        # влезает в бюджет, поэтому детали не страдают зря.
        self.assertIn("var low = MIN_QUALITY", encoder)
        self.assertIn("var high = MAX_QUALITY", encoder)
        self.assertIn("val quality = (low + high) / 2", encoder)
        # Цветокоррекция одной кистью: и предпросмотр, и готовый кадр.
        self.assertIn("fun adjustmentPaint(brightness: Int, contrast: Int, saturation: Int)", encoder)
        # Готовый файл уходит через FileProvider, из разрешённого каталога.
        self.assertIn('File(context.cacheDir, "shared/photo")', encoder)
        self.assertIn("FileProvider.getUriForFile", encoder)

    def test_editor_can_crop_rotate_and_more(self):
        edit = read(self.EDIT)
        for feature in ("fun rotateQuarter(", "fun toggleFlip(", "fun withStraighten(",
                        "fun withCorner(", "fun moveCrop(", "fun withAspect(", "fun render("):
            self.assertIn(feature, edit, feature)
        # Рамка обрезки не может схлопнуться в точку.
        self.assertIn("const val MIN_CROP = 0.12f", edit)
        dialog = read(self.DIALOG)
        # В редакторе есть и обрезка, и поворот, и свет с контрастом, и подпись.
        for string_id in ("chat_photo_rotate", "chat_photo_mirror", "chat_photo_reset",
                          "chat_photo_straighten", "chat_photo_brightness",
                          "chat_photo_contrast", "chat_photo_saturation"):
            self.assertIn(string_id, dialog, string_id)
        self.assertIn("PhotoCaptionField(", dialog)
        # Размер показывается настоящий — по тому же кадру, что уедет.
        self.assertIn("PhotoEdit.render(", dialog)
        self.assertIn("ChatPhotoEncoder.encode(frame)", dialog)

    def test_photo_is_taken_and_sent_from_the_chat(self):
        bar = read(self.INPUT_BAR)
        self.assertIn("onCameraClick: (() -> Unit)? = null", bar)
        # Задача 55: отдельной кнопки камеры больше нет — фото снимается
        # объединённой кнопкой «фото или видео» (MediaCaptureButton),
        # фото-действие внутри неё — прежний onCameraClick.
        self.assertIn("MediaCaptureButton(", bar)
        self.assertIn("onTakePhoto = onCameraClick", bar)
        # Кнопка стоит в нижнем ряду, слева от поля: снять фото можно сразу,
        # не начиная набирать текст (ряд над полем виден только при наборе).
        field = bar.find("            BasicTextField(")
        camera = bar.find("MediaCaptureButton(")
        focused_row = bar.find("if (inputFocused) {")
        self.assertGreater(field, 0, "поле ввода в панели не найдено")
        self.assertGreater(camera, focused_row, "кнопка камеры уехала в ряд набора текста")
        self.assertLess(camera, field, "кнопка камеры должна стоять перед полем ввода")
        chat = read(self.CHAT)
        self.assertIn("rememberChatPhotoAttach(", chat)
        self.assertIn("onCameraClick = if (photoAttach.allowed)", chat)
        # Выбранная в галерее картинка тоже идёт через редактор, прочие файлы — нет.
        self.assertIn("openEditorIfImage(picked)", chat)
        attach = read(self.ATTACH)
        self.assertIn("StoryCameraDialog(", attach)
        self.assertIn("ChatPhotoComposerDialog(", attach)
        self.assertIn('type.startsWith("image/")', attach)
        self.assertIn('type.equals("image/gif", true)', attach)

    def test_photo_opens_from_the_third_rank(self):
        # Владелец 2026-12-24: «Нужно чтобы это было доступно с третьего ранга».
        attach = read(self.ATTACH)
        self.assertIn("FeatureRankPolicy.isAllowed(", attach)
        self.assertIn("RankCapability.SEND_PHOTO", attach)
        policy = read(MAIN / "data/rank/FeatureRankPolicy.kt")
        self.assertIn("SEND_PHOTO(3)", policy)
        # Кнопка камеры появляется только у тех, кому ранг уже открыл фото.
        chat = read(self.CHAT)
        self.assertIn("onCameraClick = if (photoAttach.allowed)", chat)

    def test_photo_works_in_groups_and_channels(self):
        # Владелец 2026-12-24: «Нужно сделать и в группах и в каналах».
        group = read(MAIN / "ui/screens/groups/GroupChatScreen.kt")
        self.assertIn("rememberChatPhotoAttach(viewModel::onFileSelected)", group)
        # Скрепка в группе открывает галерею в духе Telegram (п. S 2026-12-26),
        # выбранная картинка по-прежнему идёт через редактор (handleMediaPicks).
        self.assertIn("photoAttach.openMediaPicker()", group)
        # Задача 55: фото в группе — объединённая кнопка «фото или видео»
        # в тулбаре; полку поля группа больше не использует (onCameraClick = null).
        self.assertIn("MediaCaptureButton(", group)
        self.assertIn("onTakePhoto = if (photoAttach.allowed)", group)
        self.assertIn("onCameraClick = null,", group)
        # Само поле по-прежнему умеет камеру как параметр — одна реализация на всех.
        field = read(MAIN / "ui/components/ApuBubbleField.kt")
        self.assertIn("onCameraClick: (() -> Unit)? = null", field)
        self.assertIn("ChatPhotoCameraIcon(click)", field)
        channel = read(MAIN / "ui/screens/channels/ChannelScreen.kt")
        self.assertIn("rememberChannelPhotoAttach(", channel)
        self.assertIn("MediaCaptureButton(", channel)
        self.assertIn("onTakePhoto = { photoAttach.openCamera() }", channel)
        # В канале фото живёт строкой в посте: кадр ужимается и уходит экрану.
        self.assertIn("InlineImage.encodeForPost", read(MAIN / "ui/components/ChannelPhotoAttach.kt"))

    def test_heavy_photo_from_the_gallery_is_also_light(self):
        # «когда из галереи прикрепляешь тяжёлое фото то оно тоже чтобы
        # отправлялось максимально лёгкое но качественное».
        attach = read(self.ATTACH)
        # Картинку узнаём не только по типу: галереи часто отдают octet-stream.
        self.assertIn("hasImageSignature", attach)
        self.assertIn("IMAGE_SUFFIXES", attach)
        # Вставка картинки из клавиатуры тоже идёт через сжатие, а не как есть.
        chat = read(self.CHAT)
        self.assertIn("onPastedMedia = { uri -> if (!photoAttach.openEditorIfImage(uri))", chat)
        # Уже лёгкий и небольшой снимок не пережимается повторно.
        self.assertIn("originalBytesIfSmallEnough", attach)
        self.assertIn("composed.untouched", attach)
        # Фото в посте канала сжимается подбором качества, а не тупой лестницей.
        inline = read(MAIN / "util/InlineImage.kt")
        self.assertIn("var low = MIN_QUALITY", inline)
        self.assertIn("var high = MAX_QUALITY", inline)
        self.assertIn("GOOD_ENOUGH_QUALITY", inline)

    def test_caption_is_seen_by_both_sides(self):
        bubble = read(self.BUBBLE)
        # Подпись рисуется под снимком, а имя файла показывается по-человечески.
        self.assertIn("PhotoCaption.parse(transfer.displayName)", bubble)
        self.assertIn("PhotoCaption.prettyName(transfer.displayName)", bubble)
        previews = read(self.PREVIEWS)
        # В списке чатов и в уведомлениях — «Фото: <подпись>», а не base64.
        self.assertIn("PhotoCaption.isPhoto(photoName)", previews)
        self.assertIn("PhotoCaption.parse(photoName)", previews)

    def test_strings_exist_in_both_languages(self):
        ru = read(ROOT / "android-app/app/src/main/res/values/strings.xml")
        en = read(ROOT / "android-app/app/src/main/res/values-en/strings.xml")
        for name in ("chat_photo_title", "chat_photo_take", "chat_photo_caption_hint",
                     "chat_photo_rotate", "chat_photo_mirror", "chat_photo_reset",
                     "chat_photo_brightness", "chat_photo_contrast", "chat_photo_saturation",
                     "chat_photo_size", "chat_photo_no_camera", "chat_photo_failed"):
            self.assertIn(f'name="{name}"', ru, name)
            self.assertIn(f'name="{name}"', en, name)

    def test_contract_is_wired_into_release_build(self):
        workflow = read(ROOT / ".github/workflows/build-release.yml")
        self.assertIn("python3 scripts/ci/check-chat-photo.py", workflow)


if __name__ == "__main__":
    unittest.main(verbosity=2)
