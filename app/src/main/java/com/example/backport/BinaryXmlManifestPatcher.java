package com.example.backport;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Changes the minSdkVersion value in Android's binary XML representation.
 *
 * <p>This class deliberately never turns the manifest into text XML. It walks the
 * ResXMLTree chunks, finds the uses-sdk start tag, and edits its Res_value in
 * place. If the attribute is missing, it adds a binary XML attribute and, when
 * necessary, the corresponding string-pool/resource-map entries.</p>
 */
public final class BinaryXmlManifestPatcher {
    private static final int RES_XML_TYPE = 0x0003;
    private static final int RES_STRING_POOL_TYPE = 0x0001;
    private static final int RES_XML_RESOURCE_MAP_TYPE = 0x0180;
    private static final int RES_XML_START_ELEMENT_TYPE = 0x0102;
    private static final int TYPE_INT_DEC = 0x10;
    private static final int ANDROID_ATTR_MIN_SDK = 0x0101020c;
    private static final String ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android";
    private static final Charset UTF_8 = Charset.forName("UTF-8");
    private static final Charset UTF_16LE = Charset.forName("UTF-16LE");

    private BinaryXmlManifestPatcher() {
    }

    public static byte[] patch(byte[] manifest, int requestedMinSdk) throws IOException {
        if (requestedMinSdk < 1) {
            throw new IOException("Minimum SDK must be at least 1");
        }
        if (manifest == null || manifest.length < 8) {
            throw new IOException("AndroidManifest.xml is too small");
        }

        int documentSize = readInt(manifest, 4);
        if (readUnsignedShort(manifest, 0) != RES_XML_TYPE
                || documentSize < 8
                || documentSize > manifest.length) {
            throw new IOException("AndroidManifest.xml is not binary XML");
        }

        StringPool pool = StringPool.read(manifest, 8, documentSize);
        List<byte[]> chunks = readChunks(manifest, 8, documentSize);
        int stringPoolChunkIndex = -1;
        int resourceMapChunkIndex = -1;
        int usesSdkChunkIndex = -1;
        int existingMinSdkValueOffset = -1;
        int androidNamespaceIndex = pool.indexOf(ANDROID_NAMESPACE);
        int minSdkNameIndex = pool.indexOf("minSdkVersion");
        int chunkOffset = 8;

        for (int i = 0; i < chunks.size(); i++) {
            byte[] chunk = chunks.get(i);
            int type = readUnsignedShort(chunk, 0);
            if (type == RES_STRING_POOL_TYPE) {
                if (stringPoolChunkIndex != -1) {
                    throw new IOException("Manifest contains multiple string pools");
                }
                stringPoolChunkIndex = i;
            } else if (type == RES_XML_RESOURCE_MAP_TYPE) {
                resourceMapChunkIndex = i;
            } else if (type == RES_XML_START_ELEMENT_TYPE && usesSdkChunkIndex == -1) {
                int nameIndex = readInt(chunk, 20);
                if ("uses-sdk".equals(pool.get(nameIndex))) {
                    usesSdkChunkIndex = i;
                    AttributeLocation location = findMinSdkAttribute(chunk, pool);
                    if (location != null) {
                        // Attribute offsets returned by findMinSdkAttribute are
                        // relative to this start-element chunk. The copy below
                        // is the complete manifest, so include the chunk's
                        // absolute document offset here.
                        existingMinSdkValueOffset = chunkOffset + location.valueDataOffset;
                    }
                }
            }
            chunkOffset += chunk.length;
        }

        if (stringPoolChunkIndex == -1) {
            throw new IOException("Manifest has no string pool");
        }
        if (usesSdkChunkIndex == -1) {
            throw new IOException("Manifest has no uses-sdk element");
        }

        // The common case only changes the four-byte data field. This also keeps
        // the original ZIP entry byte-for-byte identical apart from minSdkVersion.
        if (existingMinSdkValueOffset != -1) {
            byte[] result = Arrays.copyOf(manifest, documentSize);
            writeInt(result, existingMinSdkValueOffset, requestedMinSdk);
            // Force an integer value even if an unusual producer encoded it as a
            // reference or a string. The Res_value data field is four-byte aligned.
            writeInt(result, existingMinSdkValueOffset - 8, 0xffffffff);
            result[existingMinSdkValueOffset - 1] = (byte) TYPE_INT_DEC;
            return result;
        }

        if (minSdkNameIndex == -1 || androidNamespaceIndex == -1) {
            List<String> missingStrings = new ArrayList<String>(2);
            if (minSdkNameIndex == -1) {
                missingStrings.add("minSdkVersion");
            }
            if (androidNamespaceIndex == -1) {
                missingStrings.add(ANDROID_NAMESPACE);
            }
            AddedStrings added = pool.addStrings(missingStrings);
            chunks.set(stringPoolChunkIndex, added.chunk);
            for (int i = 0; i < missingStrings.size(); i++) {
                String value = missingStrings.get(i);
                int index = added.firstNewIndex + i;
                if ("minSdkVersion".equals(value)) {
                    minSdkNameIndex = index;
                } else {
                    androidNamespaceIndex = index;
                }
            }
            pool = StringPool.read(added.chunk, 0, added.chunk.length);
        }

        // If the resource map does not know the framework attribute, add its
        // resource ID. PackageManager uses this map when looking up attributes by
        // android.R.attr.minSdkVersion.
        if (resourceMapChunkIndex == -1) {
            chunks.add(stringPoolChunkIndex + 1,
                    ResourceMap.create(pool.count, minSdkNameIndex, ANDROID_ATTR_MIN_SDK));
            if (usesSdkChunkIndex >= stringPoolChunkIndex + 1) {
                usesSdkChunkIndex++;
            }
            resourceMapChunkIndex = stringPoolChunkIndex + 1;
        } else {
            byte[] resourceMap = chunks.get(resourceMapChunkIndex);
            byte[] updatedMap = ResourceMap.ensure(resourceMap, pool.count,
                    minSdkNameIndex, ANDROID_ATTR_MIN_SDK);
            chunks.set(resourceMapChunkIndex, updatedMap);
        }

        byte[] usesSdk = chunks.get(usesSdkChunkIndex);
        chunks.set(usesSdkChunkIndex,
                addMinSdkAttribute(usesSdk, androidNamespaceIndex, minSdkNameIndex,
                        requestedMinSdk));

        int totalSize = 8;
        for (byte[] chunk : chunks) {
            totalSize += chunk.length;
        }
        byte[] result = new byte[totalSize];
        System.arraycopy(manifest, 0, result, 0, 8);
        writeInt(result, 4, totalSize);
        int outputOffset = 8;
        for (byte[] chunk : chunks) {
            System.arraycopy(chunk, 0, result, outputOffset, chunk.length);
            outputOffset += chunk.length;
        }
        return result;
    }

    private static AttributeLocation findMinSdkAttribute(byte[] element, StringPool pool)
            throws IOException {
        if (element.length < 36) {
            throw new IOException("Malformed uses-sdk element");
        }
        // attributeStart is relative to the ResXMLTree_attrExt structure,
        // which begins at byte 16 of a start-element chunk (not to the chunk
        // itself). AAPT normally stores 0x14 here, making the absolute offset
        // 0x24.
        int attributeStart = 16 + readUnsignedShort(element, 24);
        int attributeSize = readUnsignedShort(element, 26);
        int attributeCount = readUnsignedShort(element, 28);
        if (attributeSize < 20
                || attributeStart < 16
                || attributeStart > element.length
                || attributeCount > (element.length - attributeStart) / attributeSize) {
            throw new IOException("Malformed uses-sdk attributes");
        }
        for (int i = 0; i < attributeCount; i++) {
            int attributeOffset = attributeStart + i * attributeSize;
            int nameIndex = readInt(element, attributeOffset + 4);
            if ("minSdkVersion".equals(pool.get(nameIndex))) {
                // A Res_value has size (2), res0 (1), dataType (1), data (4).
                return new AttributeLocation(attributeOffset + 16);
            }
        }
        return null;
    }

    private static byte[] addMinSdkAttribute(byte[] element, int namespaceIndex,
                                               int nameIndex, int requestedMinSdk) {
        int attributeStart = 16 + readUnsignedShort(element, 24);
        int attributeSize = readUnsignedShort(element, 26);
        int attributeCount = readUnsignedShort(element, 28);
        int insertionOffset = attributeStart + attributeSize * attributeCount;
        if (attributeSize < 20 || insertionOffset < 16 || insertionOffset > element.length) {
            throw new IllegalArgumentException("Malformed uses-sdk attributes");
        }

        byte[] attribute = new byte[20];
        writeInt(attribute, 0, namespaceIndex);
        writeInt(attribute, 4, nameIndex);
        writeInt(attribute, 8, 0xffffffff);
        writeShort(attribute, 12, 8);
        attribute[14] = 0;
        attribute[15] = (byte) TYPE_INT_DEC;
        writeInt(attribute, 16, requestedMinSdk);

        byte[] result = new byte[element.length + attribute.length];
        System.arraycopy(element, 0, result, 0, insertionOffset);
        System.arraycopy(attribute, 0, result, insertionOffset, attribute.length);
        System.arraycopy(element, insertionOffset, result, insertionOffset + attribute.length,
                element.length - insertionOffset);
        writeInt(result, 4, result.length);
        writeShort(result, 28, attributeCount + 1);
        return result;
    }

    private static List<byte[]> readChunks(byte[] data, int start, int end) throws IOException {
        List<byte[]> chunks = new ArrayList<byte[]>();
        int offset = start;
        while (offset < end) {
            if (offset + 8 > end) {
                throw new IOException("Truncated binary XML chunk");
            }
            int size = readInt(data, offset + 4);
            if (size < 8 || offset + size > end) {
                throw new IOException("Invalid binary XML chunk size");
            }
            chunks.add(Arrays.copyOfRange(data, offset, offset + size));
            offset += size;
        }
        if (offset != end) {
            throw new IOException("Binary XML chunks do not fill the document");
        }
        return chunks;
    }

    private static int readUnsignedShort(byte[] data, int offset) {
        return (data[offset] & 0xff) | ((data[offset + 1] & 0xff) << 8);
    }

    private static int readInt(byte[] data, int offset) {
        return (data[offset] & 0xff)
                | ((data[offset + 1] & 0xff) << 8)
                | ((data[offset + 2] & 0xff) << 16)
                | ((data[offset + 3] & 0xff) << 24);
    }

    private static void writeShort(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
    }

    private static void writeInt(byte[] data, int offset, int value) {
        data[offset] = (byte) value;
        data[offset + 1] = (byte) (value >>> 8);
        data[offset + 2] = (byte) (value >>> 16);
        data[offset + 3] = (byte) (value >>> 24);
    }

    private static final class AttributeLocation {
        final int valueDataOffset;

        AttributeLocation(int valueDataOffset) {
            this.valueDataOffset = valueDataOffset;
        }
    }

    private static final class ResourceMap {
        private ResourceMap() {
        }

        static byte[] create(int stringCount, int attributeIndex, int resourceId) {
            byte[] result = new byte[8 + stringCount * 4];
            writeShort(result, 0, RES_XML_RESOURCE_MAP_TYPE);
            writeShort(result, 2, 8);
            writeInt(result, 4, result.length);
            writeInt(result, 8 + attributeIndex * 4, resourceId);
            return result;
        }

        static byte[] ensure(byte[] original, int stringCount, int attributeIndex,
                             int resourceId) {
            int oldCount = Math.max(0, (original.length - 8) / 4);
            byte[] result = new byte[8 + stringCount * 4];
            writeShort(result, 0, RES_XML_RESOURCE_MAP_TYPE);
            writeShort(result, 2, 8);
            writeInt(result, 4, result.length);
            int copyCount = Math.min(oldCount, stringCount);
            if (copyCount > 0) {
                System.arraycopy(original, 8, result, 8, copyCount * 4);
            }
            writeInt(result, 8 + attributeIndex * 4, resourceId);
            return result;
        }
    }

    private static final class StringPool {
        final byte[] chunk;
        final int count;
        final int styleCount;
        final int flags;
        final int headerSize;
        final int stringsStart;
        final int stylesStart;
        final int offsetsStart;
        final int stringDataStart;
        final int stringDataEnd;
        final boolean utf8;

        private StringPool(byte[] chunk, int count, int styleCount, int flags,
                           int headerSize, int stringsStart, int stylesStart,
                           int offsetsStart, int stringDataStart, int stringDataEnd,
                           boolean utf8) {
            this.chunk = chunk;
            this.count = count;
            this.styleCount = styleCount;
            this.flags = flags;
            this.headerSize = headerSize;
            this.stringsStart = stringsStart;
            this.stylesStart = stylesStart;
            this.offsetsStart = offsetsStart;
            this.stringDataStart = stringDataStart;
            this.stringDataEnd = stringDataEnd;
            this.utf8 = utf8;
        }

        static StringPool read(byte[] data, int offset, int documentEnd) throws IOException {
            if (offset + 28 > documentEnd
                    || readUnsignedShort(data, offset) != RES_STRING_POOL_TYPE) {
                throw new IOException("Manifest has an invalid string pool");
            }
            int headerSize = readUnsignedShort(data, offset + 2);
            int size = readInt(data, offset + 4);
            int count = readInt(data, offset + 8);
            int styleCount = readInt(data, offset + 12);
            int flags = readInt(data, offset + 16);
            int stringsStart = readInt(data, offset + 20);
            int stylesStart = readInt(data, offset + 24);
            if (headerSize < 28 || size < headerSize || offset + size > documentEnd
                    || count < 0 || styleCount < 0
                    || headerSize + (count + styleCount) * 4 > size
                    || stringsStart < headerSize + (count + styleCount) * 4
                    || stringsStart > size
                    || (stylesStart != 0 && (stylesStart < stringsStart || stylesStart > size))) {
                throw new IOException("Malformed string pool");
            }
            int offsetsStart = offset + headerSize;
            int stringDataStart = offset + stringsStart;
            int stringDataEnd = offset + (stylesStart == 0 ? size : stylesStart);
            return new StringPool(Arrays.copyOfRange(data, offset, offset + size), count,
                    styleCount, flags, headerSize, stringsStart, stylesStart, offsetsStart - offset,
                    stringDataStart - offset, stringDataEnd - offset, (flags & 0x100) != 0);
        }

        int indexOf(String value) {
            for (int i = 0; i < count; i++) {
                if (value.equals(get(i))) {
                    return i;
                }
            }
            return -1;
        }

        String get(int index) {
            if (index < 0 || index >= count) {
                return null;
            }
            int relativeOffset = readInt(chunk, offsetsStart + index * 4);
            int position = stringDataStart + relativeOffset;
            if (position < stringDataStart || position >= stringDataEnd) {
                return null;
            }
            if (utf8) {
                Length8 byteLength = readLength8(chunk, position);
                Length8 utf16Length = readLength8(chunk, byteLength.nextOffset);
                int start = utf16Length.nextOffset;
                if (byteLength.length < 0 || start + byteLength.length > stringDataEnd) {
                    return null;
                }
                return new String(chunk, start, byteLength.length, UTF_8);
            }
            Length16 characterLength = readLength16(chunk, position);
            int start = characterLength.nextOffset;
            int byteLength = characterLength.length * 2;
            if (characterLength.length < 0 || start + byteLength > stringDataEnd) {
                return null;
            }
            return new String(chunk, start, byteLength, UTF_16LE);
        }

        AddedStrings addStrings(List<String> values) {
            if (values.isEmpty()) {
                return new AddedStrings(chunk, count);
            }
            byte[] originalStringData = Arrays.copyOfRange(chunk, stringDataStart, stringDataEnd);
            ByteArrayOutputStream stringData = new ByteArrayOutputStream(
                    originalStringData.length + values.size() * 24 + 4);
            stringData.write(originalStringData, 0, originalStringData.length);
            int[] newOffsets = new int[values.size()];
            for (int i = 0; i < values.size(); i++) {
                newOffsets[i] = stringData.size();
                byte[] encoded = encodeString(values.get(i), utf8);
                stringData.write(encoded, 0, encoded.length);
            }
            while ((stringData.size() & 3) != 0) {
                stringData.write(0);
            }

            byte[] styleData = styleCount == 0 || stylesStart == 0
                    ? new byte[0]
                    : Arrays.copyOfRange(chunk, stylesStart, chunk.length);
            int newCount = count + values.size();
            int newStringsStart = headerSize + (newCount + styleCount) * 4;
            int newStylesStart = styleCount == 0 ? 0 : newStringsStart + stringData.size();
            int newSize = newStringsStart + stringData.size() + styleData.length;
            byte[] result = new byte[newSize];
            System.arraycopy(chunk, 0, result, 0, headerSize);
            writeInt(result, 4, newSize);
            writeInt(result, 8, newCount);
            writeInt(result, 20, newStringsStart);
            writeInt(result, 24, newStylesStart);

            for (int i = 0; i < count; i++) {
                writeInt(result, headerSize + i * 4, readInt(chunk, offsetsStart + i * 4));
            }
            for (int i = 0; i < values.size(); i++) {
                writeInt(result, headerSize + (count + i) * 4, newOffsets[i]);
            }
            int oldStyleOffsetsStart = headerSize + count * 4;
            int newStyleOffsetsStart = headerSize + newCount * 4;
            if (styleCount > 0) {
                System.arraycopy(chunk, oldStyleOffsetsStart, result, newStyleOffsetsStart,
                        styleCount * 4);
            }
            System.arraycopy(stringData.toByteArray(), 0, result, newStringsStart,
                    stringData.size());
            if (styleData.length > 0) {
                System.arraycopy(styleData, 0, result, newStylesStart, styleData.length);
            }
            return new AddedStrings(result, count);
        }

        private static byte[] encodeString(String value, boolean utf8) {
            if (utf8) {
                byte[] bytes = value.getBytes(UTF_8);
                ByteArrayOutputStream output = new ByteArrayOutputStream(bytes.length + 8);
                writeLength8(output, value.length());
                writeLength8(output, bytes.length);
                output.write(bytes, 0, bytes.length);
                output.write(0);
                return output.toByteArray();
            }
            byte[] bytes = value.getBytes(UTF_16LE);
            ByteArrayOutputStream output = new ByteArrayOutputStream(bytes.length + 4);
            writeLength16(output, value.length());
            output.write(bytes, 0, bytes.length);
            output.write(0);
            output.write(0);
            return output.toByteArray();
        }

        private static void writeLength8(ByteArrayOutputStream output, int length) {
            if (length > 0x7f) {
                output.write((length >> 8) | 0x80);
                output.write(length & 0xff);
            } else {
                output.write(length);
            }
        }

        private static void writeLength16(ByteArrayOutputStream output, int length) {
            if (length > 0x7fff) {
                output.write((length >> 24) | 0x80);
                output.write((length >> 16) & 0xff);
                output.write((length >> 8) & 0xff);
                output.write(length & 0xff);
            } else {
                output.write(length & 0xff);
                output.write((length >> 8) & 0xff);
            }
        }

        private static Length8 readLength8(byte[] data, int offset) {
            int first = data[offset] & 0xff;
            if ((first & 0x80) == 0) {
                return new Length8(first, offset + 1);
            }
            return new Length8(((first & 0x7f) << 8) | (data[offset + 1] & 0xff), offset + 2);
        }

        private static Length16 readLength16(byte[] data, int offset) {
            int first = readUnsignedShort(data, offset);
            if ((first & 0x8000) == 0) {
                return new Length16(first, offset + 2);
            }
            int second = readUnsignedShort(data, offset + 2);
            return new Length16(((first & 0x7fff) << 16) | second, offset + 4);
        }
    }

    private static final class Length8 {
        final int length;
        final int nextOffset;

        Length8(int length, int nextOffset) {
            this.length = length;
            this.nextOffset = nextOffset;
        }
    }

    private static final class Length16 {
        final int length;
        final int nextOffset;

        Length16(int length, int nextOffset) {
            this.length = length;
            this.nextOffset = nextOffset;
        }
    }

    private static final class AddedStrings {
        final byte[] chunk;
        final int firstNewIndex;

        AddedStrings(byte[] chunk, int firstNewIndex) {
            this.chunk = chunk;
            this.firstNewIndex = firstNewIndex;
        }
    }
}
