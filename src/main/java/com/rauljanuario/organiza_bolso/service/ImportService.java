package com.rauljanuario.organiza_bolso.service;

import com.rauljanuario.organiza_bolso.dto.import_dto.ImportResponseDTO;
import com.rauljanuario.organiza_bolso.enums.CategoryType;
import com.rauljanuario.organiza_bolso.enums.FormatType;
import com.rauljanuario.organiza_bolso.enums.StatusType;
import com.rauljanuario.organiza_bolso.exception.ImportException;
import com.rauljanuario.organiza_bolso.exception.ImportNotFound;
import com.rauljanuario.organiza_bolso.exception.UserNotFoundException;
import com.rauljanuario.organiza_bolso.model.CategoryRule;
import com.rauljanuario.organiza_bolso.model.Category;
import com.rauljanuario.organiza_bolso.model.StatementImport;
import com.rauljanuario.organiza_bolso.model.Transaction;
import com.rauljanuario.organiza_bolso.model.User;
import com.rauljanuario.organiza_bolso.repository.CategoryRuleRepository;
import com.rauljanuario.organiza_bolso.repository.CategoryRepository;
import com.rauljanuario.organiza_bolso.repository.StatementImportRepository;
import com.rauljanuario.organiza_bolso.repository.TransactionRepository;
import com.rauljanuario.organiza_bolso.repository.UserRepository;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

@Service
public class ImportService {

    private static final String INVALID_FILE_MESSAGE = "A non-empty CSV or OFX file is required";
    private static final String IMPORT_NOT_FOUND_MESSAGE = "Import not found";
    private static final String CSV_REQUIRED_COLUMNS_MESSAGE = "CSV is missing a required column";
    private static final DateTimeFormatter OFX_DATE_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter BRAZILIAN_DATE_FORMAT = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final Charset WINDOWS_1252 = Charset.forName("windows-1252");
    private final StatementImportRepository statementImportRepository;
    private final TransactionRepository transactionRepository;
    private final CategoryRuleRepository categoryRuleRepository;
    private final CategoryRepository categoryRepository;
    private final UserRepository userRepository;

    public ImportService(
            StatementImportRepository statementImportRepository,
            TransactionRepository transactionRepository,
            CategoryRuleRepository categoryRuleRepository,
            CategoryRepository categoryRepository,
            UserRepository userRepository
    ) {
        this.statementImportRepository = statementImportRepository;
        this.transactionRepository = transactionRepository;
        this.categoryRuleRepository = categoryRuleRepository;
        this.categoryRepository = categoryRepository;
        this.userRepository = userRepository;
    }

    @Transactional
    public ImportResponseDTO importStatement(MultipartFile file) {
        validateFile(file);

        User user = getAuthenticatedUser();

        String fileName = file.getOriginalFilename();
        FormatType format = detectFormat(fileName);

        List<ImportedTransaction> importedTransactions = readTransactions(file, format);

        StatementImport statementImport = saveImportInProgress(fileName, format, user);

        List<CategoryRule> rules = getCategoryRules(user);
        List<Category> categories = getCategories(user);

        List<Transaction> transactions = createTransactions(
                importedTransactions, user, statementImport, rules, categories
        );

        transactionRepository.saveAll(transactions);
        completeImport(statementImport);
        return toImportResponse(statementImport, transactions.size());
    }

    @Transactional(readOnly = true)
    public List<ImportResponseDTO> getImports() {
        User user = getAuthenticatedUser();
        return statementImportRepository.findByUser_IdOrderByImportedAtDesc(user.getId()).stream()
                .map(this::toImportResponse)
                .toList();
    }

    @Transactional
    public void deleteImport(Long id) {
        User user = getAuthenticatedUser();
        StatementImport statementImport = statementImportRepository.findByIdAndUser_Id(id, user.getId())
                .orElseThrow(() -> new ImportNotFound(IMPORT_NOT_FOUND_MESSAGE));

        statementImportRepository.delete(statementImport);
    }

    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty() || file.getOriginalFilename() == null) {
            throw new ImportException(INVALID_FILE_MESSAGE);
        }
    }

    private List<ImportedTransaction> readTransactions(MultipartFile file, FormatType format) {
        try {
            String content = decodeContent(file.getBytes());
            return format == FormatType.CSV ? parseCsv(content) : parseOfx(content);
        } catch (IOException exception) {
            throw new ImportException("Could not read the statement file", exception);
        }
    }

    private StatementImport saveImportInProgress(String fileName, FormatType format, User user) {
        StatementImport statementImport = new StatementImport();
        statementImport.setFileName(fileName);
        statementImport.setFormat(format);
        statementImport.setStatus(StatusType.PROCESSING);
        statementImport.setImportedAt(LocalDateTime.now());
        statementImport.setUser(user);
        return statementImportRepository.save(statementImport);
    }

    private List<CategoryRule> getCategoryRules(User user) {
        return categoryRuleRepository.findByCategory_User_Id(user.getId()).stream()
                .sorted(Comparator.comparing(CategoryRule::getPriority))
                .toList();
    }

    private List<Category> getCategories(User user) {
        return new ArrayList<>(categoryRepository.findByUser_Id(user.getId()));
    }

    private List<Transaction> createTransactions(
            List<ImportedTransaction> importedTransactions,
            User user,
            StatementImport statementImport,
            List<CategoryRule> rules,
            List<Category> categories
    ) {
        return importedTransactions.stream()
                .map(item -> toTransaction(item, user, statementImport, rules, categories))
                .toList();
    }

    private void completeImport(StatementImport statementImport) {
        statementImport.setStatus(StatusType.COMPLETED);
        statementImportRepository.save(statementImport);
    }

    private ImportResponseDTO toImportResponse(StatementImport statementImport) {
        return toImportResponse(
                statementImport,
                transactionRepository.countByStatementImport_Id(statementImport.getId())
        );
    }

    private ImportResponseDTO toImportResponse(StatementImport statementImport, int transactionCount) {
        return new ImportResponseDTO(
                statementImport.getId(),
                statementImport.getFileName(),
                statementImport.getFormat(),
                statementImport.getStatus(),
                statementImport.getImportedAt(),
                transactionCount
        );
    }

    private Transaction toTransaction(
            ImportedTransaction item,
            User user,
            StatementImport statementImport,
            List<CategoryRule> rules,
            List<Category> categories
    ) {
        Transaction transaction = new Transaction();
        transaction.setDescription(item.description());
        transaction.setAmount(item.amount());
        transaction.setDate(item.date().atStartOfDay());
        Category importedCategory = item.categoryName() == null
                ? null
                : findOrCreateCategory(item.categoryName(), item.amount(), user, categories);
        Category category = rules.stream()
                .filter(rule -> item.description().toLowerCase(Locale.ROOT)
                        .contains(rule.getKeyword().toLowerCase(Locale.ROOT)))
                .map(CategoryRule::getCategory)
                .findFirst()
                .orElse(importedCategory);
        transaction.setCategory(category);
        transaction.setStatementImport(statementImport);
        transaction.setUser(user);
        transaction.setManuallyCategorized(false);
        transaction.setCreatedAt(LocalDateTime.now());
        return transaction;
    }

    private Category findOrCreateCategory(
            String name,
            BigDecimal amount,
            User user,
            List<Category> categories
    ) {
        Category category = categories.stream()
                .filter(item -> normalize(item.getName()).equals(normalize(name)))
                .findFirst()
                .orElseGet(() -> {
                    Category created = new Category();
                    created.setName(name);
                    created.setType(amount.signum() < 0 ? CategoryType.EXPENSE : CategoryType.INCOME);
                    created.setCreatedAt(LocalDateTime.now());
                    created.setUser(user);
                    Category saved = categoryRepository.save(created);
                    categories.add(saved);
                    return saved;
                });
        return category;
    }

    private FormatType detectFormat(String fileName) {
        String lowerName = fileName.toLowerCase(Locale.ROOT);
        if (lowerName.endsWith(".csv")) {
            return FormatType.CSV;
        }
        if (lowerName.endsWith(".ofx")) {
            return FormatType.OFX;
        }
        throw new ImportException("Only CSV and OFX files are supported");
    }

    private List<ImportedTransaction> parseCsv(String content) {
        List<String> lines = content.lines().filter(line -> !line.isBlank()).toList();
        if (lines.size() < 2) {
            throw new ImportException("CSV must contain a header and at least one transaction");
        }

        char delimiter = lines.getFirst().contains(";") ? ';' : ',';
        List<String> headers = splitCsvLine(lines.getFirst(), delimiter).stream()
                .map(this::normalize)
                .toList();

        CsvColumns columns = findCsvColumns(headers);
        List<ImportedTransaction> transactions = new ArrayList<>();
        for (int lineNumber = 1; lineNumber < lines.size(); lineNumber++) {
            transactions.add(parseCsvRow(lines.get(lineNumber), delimiter, columns, lineNumber + 1));
        }
        return transactions;
    }

    private CsvColumns findCsvColumns(List<String> headers) {
        return new CsvColumns(
                findHeader(headers, "description", "descricao", "name", "nome", "memo"),
                findHeader(headers, "amount", "valor", "valorbrl", "value"),
                findHeader(headers, "transactiondate", "date", "data", "dtposted"),
                findOptionalHeader(headers, "category", "categoria", "categoryname", "categorianame").orElse(-1)
        );
    }

    private ImportedTransaction parseCsvRow(
            String line,
            char delimiter,
            CsvColumns columns,
            int lineNumber
    ) {
        List<String> values = splitCsvLine(line, delimiter);
        validateCsvRow(values, columns, lineNumber);

        String category = columns.categoryIndex() >= 0
                && !values.get(columns.categoryIndex()).isBlank()
                ? required(values.get(columns.categoryIndex()), "category", lineNumber)
                : null;
        return new ImportedTransaction(
                required(values.get(columns.descriptionIndex()), "description", lineNumber),
                parseAmount(values.get(columns.amountIndex()), lineNumber),
                parseDate(values.get(columns.dateIndex()), lineNumber),
                category
        );
    }

    private void validateCsvRow(List<String> values, CsvColumns columns, int lineNumber) {
        int lastRequiredIndex = columns.lastIndex();
        if (values.size() <= lastRequiredIndex) {
            throw new ImportException("Invalid CSV row " + lineNumber);
        }
    }

    private List<ImportedTransaction> parseOfx(String content) {
        List<ImportedTransaction> result = new ArrayList<>();
        String[] entries = content.split("(?i)<STMTTRN>");
        for (int index = 1; index < entries.length; index++) {
            String entry = entries[index];
            String description = firstTag(entry, "NAME", "MEMO");
            String amount = firstTag(entry, "TRNAMT");
            String date = firstTag(entry, "DTPOSTED");
            if (description == null || amount == null || date == null) {
                throw new ImportException("Invalid OFX transaction");
            }
            result.add(new ImportedTransaction(description, parseAmount(amount, index), parseDate(date, index), null));
        }
        if (result.isEmpty()) {
            throw new ImportException("OFX does not contain transactions");
        }
        return result;
    }

    private String firstTag(String entry, String... tags) {
        for (String tag : tags) {
            String value = entry.replaceFirst("(?is).*?<" + tag + "[^>]*>([^<\\r\\n]+).*", "$1").trim();
            if (!value.equals(entry.trim()) && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private List<String> splitCsvLine(String line, char delimiter) {
        List<String> values = new ArrayList<>();
        StringBuilder value = new StringBuilder();
        boolean quoted = false;
        for (char character : line.toCharArray()) {
            if (character == '"') {
                quoted = !quoted;
            } else if (character == delimiter && !quoted) {
                values.add(value.toString().trim());
                value.setLength(0);
            } else {
                value.append(character);
            }
        }
        values.add(value.toString().trim());
        return values;
    }

    private int findHeader(List<String> headers, String... accepted) {
        return findOptionalHeader(headers, accepted)
                .orElseThrow(() -> new ImportException(CSV_REQUIRED_COLUMNS_MESSAGE));
    }

    private OptionalInt findOptionalHeader(List<String> headers, String... accepted) {
        for (String header : accepted) {
            int index = headers.indexOf(header);
            if (index >= 0) return java.util.OptionalInt.of(index);
        }
        for (String header : headers) {
            for (String acceptedHeader : accepted) {
                if (header.contains(acceptedHeader)) {
                    return java.util.OptionalInt.of(headers.indexOf(header));
                }
            }
        }
        return java.util.OptionalInt.empty();
    }

    private String normalize(String value) {
        return Normalizer.normalize(value.replace("\uFEFF", ""), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replaceAll("[^a-zA-Z0-9]", "")
                .toLowerCase(Locale.ROOT);
    }

    private String required(String value, String field, int line) {
        if (value == null || value.isBlank()) {
            throw new ImportException("Missing " + field + " on row " + line);
        }
        return value.trim();
    }

    private BigDecimal parseAmount(String value, int line) {
        try {
            String normalized = value.trim()
                    .replaceAll("[^\\d,.-]", "")
                    .replace(" ", "");
            if (normalized.contains(",") && normalized.contains(".")) {
                normalized = normalized.lastIndexOf(',') > normalized.lastIndexOf('.')
                        ? normalized.replace(".", "").replace(',', '.')
                        : normalized.replace(",", "");
            } else {
                normalized = normalized.replace(',', '.');
            }
            return new BigDecimal(normalized);
        } catch (NumberFormatException exception) {
            throw new ImportException("Invalid amount on transaction " + line, exception);
        }
    }

    private String decodeContent(byte[] bytes) {
        String utf8Content = new String(bytes, StandardCharsets.UTF_8);
        return utf8Content.indexOf('\uFFFD') >= 0
                ? new String(bytes, WINDOWS_1252)
                : utf8Content;
    }

    private LocalDate parseDate(String value, int line) {
        String normalized = value.trim();
        try {
            if (normalized.matches("\\d{8}.*")) {
                return LocalDate.parse(normalized.substring(0, 8), OFX_DATE_FORMAT);
            }
            return LocalDate.parse(normalized, DateTimeFormatter.ISO_LOCAL_DATE);
        } catch (DateTimeParseException exception) {
            try {
                return LocalDate.parse(normalized, BRAZILIAN_DATE_FORMAT);
            } catch (DateTimeParseException ignored) {
                throw new ImportException("Invalid date on transaction " + line, exception);
            }
        }
    }

    private User getAuthenticatedUser() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()
                || authentication.getName() == null || authentication.getName().isBlank()) {
            throw new UserNotFoundException("User not authenticated");
        }
        return userRepository.findByEmail(authentication.getName())
                .orElseThrow(() -> new UserNotFoundException("User not found"));
    }

    private record CsvColumns(int descriptionIndex, int amountIndex, int dateIndex, int categoryIndex) {
        private int lastIndex() {
            return Math.max(descriptionIndex, Math.max(amountIndex, Math.max(dateIndex, categoryIndex)));
        }
    }

    private record ImportedTransaction(String description, BigDecimal amount, LocalDate date, String categoryName) {
    }
}
