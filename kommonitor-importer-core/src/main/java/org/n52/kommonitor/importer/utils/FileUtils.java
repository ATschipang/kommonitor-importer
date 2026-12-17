package org.n52.kommonitor.importer.utils;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.lang3.Strings;
import org.apache.tika.detect.icu4j.CharsetDetector;
import org.apache.tika.detect.icu4j.CharsetMatch;
import org.n52.kommonitor.importer.analysis.AnalysisBudget;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.common.collect.Sets;

public class FileUtils {
	
	private static final Logger LOGGER = LoggerFactory.getLogger(FileUtils.class);

    /**
     * Checks if encoding of a File is UTF-8
     *
     * @param inputFile Input File to check the encoding for
     * @return True if File encoding is UTF-8
     * @throws IOException if reading of the File or charset detection fails
     */
    public static boolean isFileEncodingUtf8(File inputFile) throws IOException {
        return isUtf8(getFileEncoding(inputFile));
    }

    /***
     * Detects the most likely encoding of a file by using {@link CharsetDetector}
     *
     * @param file File to detect the charset for
     * @return The most likely charset as String
     * @throws IOException if reading of the File or charset detection fails
     */
    public static String getFileEncoding(File file) throws IOException {
        try (FileInputStream fileInputStream = new FileInputStream(file)) {
            return getInputStreamEncoding(fileInputStream);
        }
    }

    /***
     * Detects the most likely charset of an InputStream by using {@link CharsetDetector}
     *
     * @param input InputStream to detect the charset for
     * @return The most likely charset as String
     * @throws IOException if reading of the InputStream or charset detection fails
     */
    public static String getInputStreamEncoding(InputStream input) throws IOException {
        CharsetDetector charsetDetector = new CharsetDetector();
        BufferedInputStream buffInput = null; // close new BufferedInputStream
        try {
            charsetDetector.setText(
                input instanceof BufferedInputStream ? input : (buffInput = new BufferedInputStream(input)));
            charsetDetector.enableInputFilter(true);
            CharsetMatch cm = charsetDetector.detect();
            return cm == null ? StandardCharsets.UTF_8.name() : cm.getName();
        } finally {
            IOUtils.closeQuietly(buffInput);
        }
    }

    /**
     * Prefers UTF-8 for CSV if the entire stream is valid UTF-8 text.
     * The caller owns the stream and can reopen the source for conversion.
     */
    public static String getCsvEncoding(InputStream input) throws IOException {
        AnalysisBudget.check();
        BufferedInputStream buffered = input instanceof BufferedInputStream existing
                ? existing
                : new BufferedInputStream(input);
        String detected = getInputStreamEncoding(buffered);
        if (detected.startsWith("ISO-2022-")) {
            return detected; // The escape sequences are also valid UTF-8 bytes.
        }
        CharsetDecoder decoder = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        InputStreamReader reader = new InputStreamReader(buffered, decoder);
        char[] chars = new char[8192];
        try {
            int count;
            while ((count = reader.read(chars)) != -1) {
                AnalysisBudget.check();
                for (int i = 0; i < count; i++) {
                    if (chars[i] == '\0') {
                        // UTF-16 and UTF-32 without a BOM may also decode as UTF-8 with NULs.
                        return detected;
                    }
                }
            }
            return StandardCharsets.UTF_8.name();
        } catch (CharacterCodingException invalidUtf8) {
            return isUtf8(detected) ? StandardCharsets.ISO_8859_1.name() : detected;
        }
    }

    /***
     * Converts the encoding of a file to UTF-8 if the file is not already encoded in UTF-8. Conversion is done by
     * creating a UTF-8 encoded copy of the file. The encoding of the original file will be guessed by a
     * {@link CharsetDetector}.
     *
     * @param inputFile Input file, which may have a not a UTF-8 encoding
     * @param outputFile Empty output file
     * @return Output file with the same content as the input but in UTF8 encoding
     * @throws IOException if encoding detection or conversion fails
     */
    public static File convertFileToUtf8(File inputFile, File outputFile) throws IOException {
        LOGGER.debug("Detecting input file encoding and convert it to UTF-8 if necessary.");
        final String encoding = getFileEncoding(inputFile);
        LOGGER.debug("Detected '{}' as encoding for dataset.", encoding);
        if (StringUtils.isEmpty(encoding)) {
            LOGGER.warn("inputFile encoding can not parsed!");
        	return inputFile;
        }
        if (isUtf8(encoding)) {
            LOGGER.debug("Input file is already UTF-8, no need convert.");
            return inputFile;
        }
        return convertFileToUtf8(inputFile, outputFile, encoding);
    }

    /***
     * Converts the encoding of a file to UTF-8 if the file is not already encoded in UTF-8. Conversion is done by
     * creating a UTF-8 encoded copy of the file.
     *
     * @param inputFile Input file, which may have a not a UTF-8 encoding
     * @param outputFile Empty output file
     * @param encoding The encoding of the input file
     * @return Output file with the same content as the input but in UTF8 encoding
     * @throws IOException if file creation or conversion of encoding fails
     */
    public static File convertFileToUtf8(File inputFile, File outputFile, String encoding) throws IOException {
        if (!outputFile.exists()) {
            boolean created = outputFile.createNewFile();
            if (created) {
                LOGGER.debug("Successfully created file '{}'", outputFile.getName());
            } else {
                LOGGER.debug("File '{}' already exists.", outputFile.getName());
            }
        }

        try (FileInputStream inputStream = new FileInputStream(inputFile);
             InputStreamReader inputReader = new InputStreamReader(inputStream, encoding);
             // output
             FileOutputStream outputStream = new FileOutputStream(outputFile);
             OutputStreamWriter outputWriter = new OutputStreamWriter(outputStream, StandardCharsets.UTF_8)) {
                IOUtils.copy(inputReader, outputWriter);
        }

        // delete inputFile after all streams have been closed
        inputFile.delete();

        return outputFile;
    }

    private static boolean isUtf8(String encoding) {
        final Set<String> aliases = Sets.newHashSet("utf-8", "utf_8", "utf8");
        for (String utf8 : aliases) {
            if (Strings.CI.equals(utf8, encoding)) {
                return true;
            }
        }
        return false;
    }

}
