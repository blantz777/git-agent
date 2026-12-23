/*
 * Copyright (C) 2026 Brian Lantz
 *
 * This program is free software: you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation, either version 3 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT ANY
 * WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A
 * PARTICULAR PURPOSE. See the GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License along with
 * this program. If not, see <https://www.gnu.org/licenses/>.
 */
package net.blantz.gitagent.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * The entities of an app, read from the planner's JSON, from which git-agent writes each entity's
 * CRUD code and tests itself ({@link CrudBackend}, {@link CrudWeb}) instead of asking the coder.
 * Runs 33–40 failed mostly on coder-written CRUD code and tests that didn't match each other.
 *
 * <p>Names are normalized (entities {@code PascalCase}, fields {@code camelCase}, enum values
 * {@code UPPER_SNAKE}), an {@code id} field is dropped (every entity has one), and entities are
 * ordered so each comes after the ones it refers to.
 *
 * @param entities the entities, referenced ones first
 */
record DomainModel(List<Entity> entities) {

  /** A field's type. */
  enum Type {
    STRING,
    TEXT,
    EMAIL,
    INT,
    DECIMAL,
    BOOLEAN,
    DATE,
    DATETIME,
    ENUM,
    REF
  }

  /**
   * One field.
   *
   * @param name camelCase name; a reference's is the related entity's role, {@code project}, and
   *     its id is {@code projectId}
   * @param type the type
   * @param enumName an enum's type name, else null
   * @param values an enum's values, else empty
   * @param ref a reference's entity name, else null
   * @param required whether it must be set
   * @param unique whether two rows may not share it
   * @param positive whether a number must be above zero
   * @param notPast whether a date may not be before today
   * @param example a sample value for the form's placeholder, else empty
   */
  record Field(
      String name,
      Type type,
      @Nullable String enumName,
      List<String> values,
      @Nullable String ref,
      boolean required,
      boolean unique,
      boolean positive,
      boolean notPast,
      String example) {

    /**
     * The entity a reference refers to.
     *
     * @return {@link #ref}, which a {@link Type#REF} field always has
     */
    String refEntity() {
      return Objects.requireNonNull(ref, "not a reference");
    }

    /**
     * An enum's type name.
     *
     * @return {@link #enumName}, which a {@link Type#ENUM} field always has
     */
    String enumType() {
      return Objects.requireNonNull(enumName, "not an enum");
    }
  }

  /**
   * One entity.
   *
   * @param name PascalCase name
   * @param fields its fields, without the id
   * @param icon its menu icon, one of {@link #ICONS}
   * @param purpose one sentence for its form page, else empty
   */
  record Entity(String name, List<Field> fields, String icon, String purpose) {

    /**
     * The collection name, such as {@code mealPlans}.
     *
     * @return the plural
     */
    String plural() {
      return DomainModel.plural(name);
    }

    /**
     * The field by name.
     *
     * @param field the name
     * @return the field, or null
     */
    @Nullable Field field(@Nullable String field) {
      return fields.stream().filter(f -> f.name().equals(field)).findFirst().orElse(null);
    }

    /**
     * A field this entity is known to have, such as its {@link #label} or {@link #fallbackLabel}.
     *
     * @param field the field's name
     * @return the field
     */
    Field fieldNamed(@Nullable String field) {
      return Objects.requireNonNull(field(field), "no such field");
    }

    /**
     * The field that names a row in lists and menus: {@code name}, {@code title} or {@code label},
     * else the first text field.
     *
     * @return its name, or null when there is none (the id is shown)
     */
    @Nullable String label() {
      for (String preferred : List.of("name", "title", "label")) {
        Field candidate = field(preferred);
        if (candidate != null && candidate.type() == Type.STRING) {
          return preferred;
        }
      }
      return fields.stream()
          .filter(f -> f.type() == Type.STRING || f.type() == Type.EMAIL)
          .map(Field::name)
          .findFirst()
          .orElse(null);
    }

    /**
     * What names a row when no short text field does (git-agent#10): its first long text field,
     * else its first date or date-time field. Lists, menus and pickers show it in place of the id.
     *
     * @return the field's name, or null when the entity has a {@link #label()} or neither kind
     */
    @Nullable String fallbackLabel() {
      if (label() != null) {
        return null;
      }
      return fields.stream()
          .filter(f -> f.type() == Type.TEXT)
          .map(Field::name)
          .findFirst()
          .or(
              () ->
                  fields.stream()
                      .filter(f -> f.type() == Type.DATE || f.type() == Type.DATETIME)
                      .map(Field::name)
                      .findFirst())
          .orElse(null);
    }

    /**
     * The references among the fields.
     *
     * @return the reference fields
     */
    List<Field> refs() {
      return fields.stream().filter(f -> f.type() == Type.REF).toList();
    }
  }

  /**
   * An enum type.
   *
   * @param name its name
   * @param values its values
   */
  record EnumType(String name, List<String> values) {}

  /** The icons the web app draws itself; an entity names one for its menu entry. */
  static final List<String> ICONS =
      List.of(
          "dashboard",
          "list",
          "person",
          "people",
          "pet",
          "calendar",
          "clock",
          "syringe",
          "heart",
          "money",
          "receipt",
          "box",
          "cart",
          "book",
          "ticket",
          "building",
          "home",
          "briefcase",
          "tag",
          "clipboard",
          "chart",
          "star",
          "bell");

  private static final ObjectMapper JSON = new ObjectMapper();

  // Words a type or member can't be named in Java or TypeScript, or names the scaffold uses.
  private static final Set<String> RESERVED =
      Set.of(
          "abstract",
          "boolean",
          "break",
          "case",
          "catch",
          "class",
          "const",
          "continue",
          "default",
          "delete",
          "do",
          "double",
          "else",
          "enum",
          "export",
          "extends",
          "false",
          "final",
          "finally",
          "float",
          "for",
          "function",
          "goto",
          "if",
          "implements",
          "import",
          "in",
          "instanceof",
          "int",
          "interface",
          "let",
          "long",
          "native",
          "new",
          "null",
          "number",
          "object",
          "package",
          "private",
          "protected",
          "public",
          "record",
          "return",
          "short",
          "static",
          "string",
          "super",
          "switch",
          "synchronized",
          "this",
          "throw",
          "throws",
          "transient",
          "true",
          "try",
          "typeof",
          "var",
          "void",
          "volatile",
          "while",
          "yield",
          "application",
          "error",
          "date",
          "list",
          "map",
          "set",
          "optional",
          "exception",
          "app");

  /**
   * Reads a model from the planner's answer: the JSON object in it, fenced or not.
   *
   * @param answer the answer
   * @return the model
   * @throws IllegalArgumentException with the reason, when it isn't a usable model
   */
  static DomainModel parse(String answer) {
    String text = answer == null ? "" : answer;
    int start = text.indexOf('{');
    int end = text.lastIndexOf('}');
    if (start < 0 || end < start) {
      throw new IllegalArgumentException("no JSON object in the answer");
    }
    JsonNode root;
    try {
      root = JSON.readTree(text.substring(start, end + 1));
    } catch (java.io.IOException e) {
      throw new IllegalArgumentException("the JSON doesn't parse: " + e.getMessage(), e);
    }
    JsonNode list = root.path("entities");
    if (!list.isArray() || list.isEmpty()) {
      throw new IllegalArgumentException("no entities");
    }
    Map<String, Entity> byName = new LinkedHashMap<>();
    Map<String, List<String>> enumValues = new LinkedHashMap<>();
    for (JsonNode e : list) {
      String name = pascal(e.path("name").asText(""));
      if (name.isEmpty() || RESERVED.contains(name.toLowerCase(Locale.ROOT))) {
        throw new IllegalArgumentException(
            "entity name '" + e.path("name").asText("") + "' is empty or reserved");
      }
      if (byName.containsKey(name)) {
        throw new IllegalArgumentException("entity " + name + " is listed twice");
      }
      if (!e.path("fields").isArray()) {
        throw new IllegalArgumentException("entity " + name + " has no fields list");
      }
      List<Field> fields = new ArrayList<>();
      for (JsonNode f : e.path("fields")) {
        Field field = field(name, f, enumValues);
        if (field != null && fields.stream().noneMatch(x -> x.name().equals(field.name()))) {
          fields.add(field);
        }
      }
      String icon = e.path("icon").asText("").strip().toLowerCase(Locale.ROOT);
      byName.put(
          name,
          new Entity(
              name,
              List.copyOf(fields),
              ICONS.contains(icon) ? icon : "list",
              plainText(e.path("purpose").asText(""), MAX_PURPOSE)));
    }
    for (Entity entity : byName.values()) {
      for (Field ref : entity.refs()) {
        if (!byName.containsKey(ref.refEntity())) {
          throw new IllegalArgumentException(
              entity.name()
                  + "."
                  + ref.name()
                  + " refers to "
                  + ref.refEntity()
                  + ", not an entity");
        }
      }
    }
    return new DomainModel(ordered(new ArrayList<>(byName.values())));
  }

  // One field, or null for the id; enum names that clash with different values get the entity's
  // name in front.
  private static @Nullable Field field(
      String entity, JsonNode f, Map<String, List<String>> enumValues) {
    String name = camel(f.path("name").asText(""));
    Type type = type(f.path("type").asText(""));
    if (name.isEmpty() || "id".equals(name)) {
      return null;
    }
    @Nullable String ref = null;
    if (type == Type.REF) {
      ref = pascal(f.path("ref").asText(f.path("entity").asText("")));
      if (name.endsWith("Id")) {
        name = name.substring(0, name.length() - 2);
      }
    }
    if (RESERVED.contains(name.toLowerCase(Locale.ROOT))) {
      name = name + "Value";
    }
    @Nullable String enumName = null;
    List<String> values = List.of();
    if (type == Type.ENUM) {
      List<String> read = new ArrayList<>();
      f.path("values").forEach(v -> read.add(constant(v.asText(""))));
      values = read.stream().filter(v -> !v.isEmpty()).distinct().toList();
      if (values.isEmpty()) {
        throw new IllegalArgumentException(entity + "." + name + " is an enum with no values");
      }
      enumName = pascal(f.path("enum").asText(name));
      List<String> known = enumValues.get(enumName);
      if (known != null && !known.equals(values)) {
        enumName = entity + pascal(name);
      }
      enumValues.putIfAbsent(enumName, values);
    }
    boolean number = type == Type.INT || type == Type.DECIMAL;
    boolean date = type == Type.DATE || type == Type.DATETIME;
    boolean text = type == Type.STRING || type == Type.EMAIL;
    return new Field(
        name,
        type,
        enumName,
        values,
        ref,
        f.path("required").asBoolean(false),
        (text || type == Type.INT) && f.path("unique").asBoolean(false),
        number && f.path("positive").asBoolean(false),
        date && f.path("notPast").asBoolean(false),
        date || type == Type.BOOLEAN || type == Type.ENUM || type == Type.REF
            ? ""
            : plainText(f.path("example").asText(""), MAX_EXAMPLE));
  }

  private static final int MAX_PURPOSE = 140;
  private static final int MAX_EXAMPLE = 60;

  /**
   * Model-written text for a page, safe in JSX text and double-quoted attributes: no double quotes,
   * backticks, braces or angle brackets, spaces collapsed, cut to a length.
   *
   * @param raw the text
   * @param max the longest it may be
   * @return the text
   */
  static String plainText(String raw, int max) {
    String t = raw.replaceAll("[\"`{}<>\\\\]", "").replaceAll("\\s+", " ").strip();
    return t.length() > max ? t.substring(0, max).strip() : t;
  }

  private static Type type(String raw) {
    String t = raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
    return switch (t) {
      case "text", "longtext", "description", "textarea", "clob" -> Type.TEXT;
      case "email" -> Type.EMAIL;
      case "int", "integer", "long", "short", "count" -> Type.INT;
      case "decimal", "double", "float", "number", "money", "price", "currency", "bigdecimal" ->
          Type.DECIMAL;
      case "boolean", "bool" -> Type.BOOLEAN;
      case "date", "localdate" -> Type.DATE;
      case "datetime", "timestamp", "localdatetime", "instant", "time" -> Type.DATETIME;
      case "enum" -> Type.ENUM;
      case "ref", "reference", "relation", "manytoone", "foreignkey", "fk" -> Type.REF;
      default -> Type.STRING;
    };
  }

  // Each entity after the ones it refers to, keeping the given order otherwise; an optional
  // reference gives way when nothing else can come next.
  private static List<Entity> ordered(List<Entity> entities) {
    List<Entity> result = new ArrayList<>();
    List<Entity> left = new ArrayList<>(entities);
    while (!left.isEmpty()) {
      Entity next = firstReady(left, result, false);
      if (next == null) {
        next = firstReady(left, result, true);
      }
      if (next == null) {
        throw new IllegalArgumentException(
            "required references form a loop among "
                + left.stream().map(Entity::name).collect(Collectors.joining(", ")));
      }
      result.add(next);
      left.remove(next);
    }
    return List.copyOf(result);
  }

  private static @Nullable Entity firstReady(
      List<Entity> left, List<Entity> placed, boolean requiredOnly) {
    for (Entity e : left) {
      boolean ready =
          e.refs().stream()
              .filter(r -> !requiredOnly || r.required())
              .filter(r -> !r.refEntity().equals(e.name()) || r.required())
              .allMatch(r -> placed.stream().anyMatch(p -> p.name().equals(r.refEntity())));
      if (ready) {
        return e;
      }
    }
    return null;
  }

  /**
   * The entity by name.
   *
   * @param name the name
   * @return the entity, or null
   */
  @Nullable Entity entity(String name) {
    return entities.stream().filter(e -> e.name().equals(name)).findFirst().orElse(null);
  }

  /**
   * An entity the model is known to have, such as one a reference or child list names.
   *
   * @param name the entity's name
   * @return the entity
   */
  Entity entityNamed(String name) {
    return Objects.requireNonNull(entity(name), "no such entity");
  }

  /**
   * The references to an entity: each as {@code [entity, field]}.
   *
   * @param name the referenced entity
   * @return the referring entity and field, in model order
   */
  List<List<String>> children(String name) {
    List<List<String>> children = new ArrayList<>();
    for (Entity e : entities) {
      for (Field r : e.refs()) {
        if (r.refEntity().equals(name)) {
          children.add(List.of(e.name(), r.name()));
        }
      }
    }
    return children;
  }

  /**
   * The enum types, each once, in model order.
   *
   * @return the enums
   */
  List<EnumType> enums() {
    Map<String, List<String>> enums = new LinkedHashMap<>();
    for (Entity e : entities) {
      for (Field f : e.fields()) {
        if (f.type() == Type.ENUM) {
          enums.putIfAbsent(f.enumType(), f.values());
        }
      }
    }
    return enums.entrySet().stream().map(x -> new EnumType(x.getKey(), x.getValue())).toList();
  }

  /**
   * One line per entity for prompts: its path and fields.
   *
   * @return the summary
   */
  String summary() {
    StringBuilder sb = new StringBuilder();
    for (Entity e : entities) {
      sb.append("- ")
          .append(e.name())
          .append(" (/api/")
          .append(kebab(e.plural()))
          .append("): ")
          .append(e.fields().stream().map(DomainModel::describe).collect(Collectors.joining(", ")))
          .append('\n');
    }
    return sb.toString();
  }

  static String describe(Field f) {
    String type =
        switch (f.type()) {
          case REF -> "→ " + f.refEntity();
          case ENUM -> f.enumType() + " " + f.values();
          default -> f.type().name().toLowerCase(Locale.ROOT);
        };
    return f.name()
        + " "
        + type
        + (f.required() ? " required" : "")
        + (f.unique() ? " unique" : "")
        + (f.positive() ? " positive" : "")
        + (f.notPast() ? " not past" : "");
  }

  // ── Names ─────────────────────────────────────────────────────────────────

  /**
   * A name's plural, keeping its case: {@code Category} → {@code categories}, {@code MealPlan} →
   * {@code mealPlans}.
   *
   * @param name a PascalCase or camelCase name
   * @return the camelCase plural
   */
  static String plural(String name) {
    String base = camel(name);
    String lower = base.toLowerCase(Locale.ROOT);
    if (lower.endsWith("person")) {
      return base.substring(0, base.length() - "person".length())
          + (base.length() == "person".length() ? "people" : "People");
    }
    if (lower.matches(".*[^aeiou]y")) {
      return base.substring(0, base.length() - 1) + "ies";
    }
    if (lower.matches(".*(s|x|z|ch|sh)")) {
      return base + "es";
    }
    return base + "s";
  }

  /**
   * {@code meal_plan}, {@code meal plan}, {@code mealPlan} → {@code MealPlan}.
   *
   * @param raw the name
   * @return PascalCase
   */
  static String pascal(String raw) {
    StringBuilder sb = new StringBuilder();
    for (String part : raw.strip().split("[^A-Za-z0-9]+")) {
      if (!part.isEmpty()) {
        sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
      }
    }
    String s = sb.toString();
    return !s.isEmpty() && Character.isDigit(s.charAt(0)) ? "X" + s : s;
  }

  /**
   * {@code Birth-Date} → {@code birthDate}.
   *
   * @param raw the name
   * @return camelCase
   */
  static String camel(String raw) {
    String p = pascal(raw);
    return p.isEmpty() ? p : Character.toLowerCase(p.charAt(0)) + p.substring(1);
  }

  /**
   * {@code mealPlans} → {@code meal-plans}.
   *
   * @param camel a camelCase name
   * @return kebab-case
   */
  static String kebab(String camel) {
    return camel.replaceAll("([a-z0-9])([A-Z])", "$1-$2").toLowerCase(Locale.ROOT);
  }

  /**
   * {@code estimateHours} → {@code Estimate hours}, for labels.
   *
   * @param camel a camelCase name
   * @return words, the first capitalized
   */
  static String words(String camel) {
    String w = kebab(camel).replace('-', ' ');
    return w.isEmpty() ? w : Character.toUpperCase(w.charAt(0)) + w.substring(1);
  }

  /**
   * {@code in progress} → {@code IN_PROGRESS}.
   *
   * @param raw an enum value
   * @return UPPER_SNAKE
   */
  static String constant(String raw) {
    String c =
        raw.strip()
            .replaceAll("([a-z0-9])([A-Z])", "$1_$2")
            .replaceAll("[^A-Za-z0-9]+", "_")
            .replaceAll("^_+|_+$", "")
            .toUpperCase(Locale.ROOT);
    return !c.isEmpty() && Character.isDigit(c.charAt(0)) ? "V_" + c : c;
  }
}
