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
package com.lantz.gitagent.tools;

import com.lantz.gitagent.tools.DomainModel.Entity;
import com.lantz.gitagent.tools.DomainModel.Field;
import com.lantz.gitagent.tools.DomainModel.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * The Spring Boot CRUD code git-agent writes for each entity of a {@link DomainModel}, with tests
 * that pass and cover it: the JPA entity and its enums, a DTO record with the field checks, a
 * repository, a service (404 for a missing row, 409 for a duplicate unique value or a row still
 * referred to, 400 for a reference to a missing row), a controller under {@code /api/<plural>}, an
 * error handler that answers {@code {"status", "message"}}, and seed data. Business rules go in
 * each entity's {@code <Entity>Rules} class, which the service calls before every save; that class
 * is the coder's to write.
 */
final class CrudBackend {

  /** Properties added to the scaffold's: quoted names, so an entity or field may be a SQL word. */
  static final String PROPERTIES =
      "\n# Quoted table and column names, so an entity or field may be named like a SQL keyword.\n"
          + "spring.jpa.properties.hibernate.globally_quoted_identifiers=true\n";

  private CrudBackend() {}

  /**
   * The files for every entity.
   *
   * @param model the entities
   * @param pkg the base package
   * @return path → content
   */
  static Map<String, String> files(DomainModel model, String pkg) {
    Map<String, String> files = new LinkedHashMap<>();
    String main = "src/main/java/" + pkg.replace('.', '/') + "/";
    String test = "src/test/java/" + pkg.replace('.', '/') + "/";
    for (DomainModel.EnumType e : model.enums()) {
      files.put(main + "model/" + e.name() + ".java", enumType(pkg, e));
    }
    for (Entity e : model.entities()) {
      String n = e.name();
      files.put(main + "model/" + n + ".java", new EntityFiles(model, pkg, e).entity());
      files.put(main + "dto/" + n + "Dto.java", new EntityFiles(model, pkg, e).dto());
      files.put(
          main + "repository/" + n + "Repository.java",
          new EntityFiles(model, pkg, e).repository());
      files.put(main + "service/" + n + "Rules.java", new EntityFiles(model, pkg, e).rules());
      files.put(main + "service/" + n + "Service.java", new EntityFiles(model, pkg, e).service());
      files.put(
          main + "controller/" + n + "Controller.java",
          OpenApiAnnotations.annotate(new EntityFiles(model, pkg, e).controller()));
      files.put(
          test + "service/" + n + "ServiceTest.java", new EntityFiles(model, pkg, e).serviceTest());
      files.put(
          test + "controller/" + n + "ControllerTest.java",
          new EntityFiles(model, pkg, e).controllerTest());
    }
    files.put(main + "exception/ApiExceptionHandler.java", exceptionHandler(pkg));
    files.put(test + "exception/ApiExceptionHandlerTest.java", exceptionHandlerTest(pkg));
    files.put(main + "config/DataSeeder.java", seeder(model, pkg));
    files.put(test + "OpenApiPathsTest.java", openApiPathsTest(model, pkg));
    return files;
  }

  // Every entity's CRUD paths are in the OpenAPI spec springdoc serves (git-agent#3).
  private static String openApiPathsTest(DomainModel model, String pkg) {
    StringBuilder checks = new StringBuilder();
    for (Entity e : model.entities()) {
      String path = "/api/" + DomainModel.kebab(e.plural());
      checks
          .append("                .andExpect(jsonPath(\"$.paths['")
          .append(path)
          .append("'].get\").exists())\n                .andExpect(jsonPath(\"$.paths['")
          .append(path)
          .append("/{id}'].delete\").exists())\n");
    }
    return "package "
        + pkg
        + ";\n\n"
        + "import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;\n"
        + "import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;\n"
        + "import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;\n\n"
        + "import org.junit.jupiter.api.Test;\n"
        + "import org.springframework.beans.factory.annotation.Autowired;\n"
        + "import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;\n"
        + "import org.springframework.boot.test.context.SpringBootTest;\n"
        + "import org.springframework.test.web.servlet.MockMvc;\n\n"
        + "/** Every entity's CRUD is documented in the OpenAPI spec. */\n"
        + "@SpringBootTest\n@AutoConfigureMockMvc\nclass OpenApiPathsTest {\n\n"
        + "    @Autowired\n    private MockMvc mvc;\n\n"
        + "    @Test\n    void everyEntityIsDocumented() throws Exception {\n"
        + "        mvc.perform(get(\"/v3/api-docs\"))\n"
        + "                .andExpect(status().isOk())\n"
        + checks
        + "                ;\n    }\n}\n";
  }

  /**
   * Whether the coder may rewrite a templated file: an entity's rules class.
   *
   * @param path the file's path
   * @return whether it is the coder's to fill in
   */
  static boolean rewritable(String path) {
    return path.matches("src/main/java/.*/service/\\w+Rules\\.java");
  }

  /**
   * One paragraph for the planner and the coder: what is written and where the app's own code goes.
   *
   * @param model the entities
   * @param pkg the base package
   * @return the note
   */
  static String notes(DomainModel model, String pkg) {
    String names = model.entities().stream().map(Entity::name).collect(Collectors.joining(", "));
    return "The CRUD for every entity is already written, with passing tests (do not list or"
        + " rewrite these files): for each of "
        + names
        + ", "
        + pkg
        + ".model.<Entity> (JPA entity; enums in the same package), "
        + pkg
        + ".dto.<Entity>Dto (a record: id, the fields, and <ref>Id for each reference), "
        + pkg
        + ".repository.<Entity>Repository (JpaRepository<Entity, Long>), "
        + pkg
        + ".service.<Entity>Service (list, get, create, update, delete, find(id) returning the"
        + " entity, toDto(entity)), "
        + pkg
        + ".controller.<Entity>Controller (GET/POST /api/<plural>, GET/PUT/DELETE"
        + " /api/<plural>/{id}, list filters ?<ref>Id=), and their tests; "
        + pkg
        + ".exception.ApiExceptionHandler turns a ResponseStatusException into {\"status\","
        + " \"message\"} JSON, and "
        + pkg
        + ".config.DataSeeder seeds three rows per entity. The entities:\n"
        + model.summary()
        + "Write only what the description asks beyond that CRUD:\n"
        + "- A business rule (a state that may not change back, a date or amount that depends on"
        + " another field, a limit) goes in "
        + pkg
        + ".service.<Entity>Rules, which already exists with an empty `public void check(<Entity>"
        + " before, <Entity> after)` that the service calls before every save (before is null"
        + " when creating): plan that file to rewrite it, throwing new"
        + " ResponseStatusException(HttpStatus.BAD_REQUEST or CONFLICT, \"a message for the"
        + " user\") to refuse, plus <Entity>RulesTest.java in the test package service/.\n"
        + "- Each extra endpoint the description names, and no other, is a new controller,"
        + " service and DTO of its own, using the repositories above, with a test for each.\n"
        + "Unique values, required fields, positive numbers and dates not in the past are"
        + " already checked.";
  }

  // ── Per-entity code ───────────────────────────────────────────────────────

  /** Writes one entity's files; each method starts a fresh import list. */
  private static final class EntityFiles {
    private final DomainModel model;
    private final String pkg;
    private final Entity e;
    private final String name;
    private final String var;
    // Replaced by fresh() at the start of each file.
    private Imports imports = new Imports(Set.of());

    EntityFiles(DomainModel model, String pkg, Entity e) {
      this.model = model;
      this.pkg = pkg;
      this.e = e;
      this.name = e.name();
      this.var = DomainModel.camel(e.name());
    }

    private Imports fresh(String self) {
      Set<String> taken = new TreeSet<>();
      model.entities().forEach(x -> taken.add(x.name()));
      model.enums().forEach(x -> taken.add(x.name()));
      taken.add(self);
      imports = new Imports(taken);
      return imports;
    }

    // ── Entity ──
    String entity() {
      Imports im = fresh(name);
      StringBuilder body = new StringBuilder();
      String id = im.use("jakarta.persistence.Id");
      String gen = im.use("jakarta.persistence.GeneratedValue");
      String strategy = im.use("jakarta.persistence.GenerationType");
      body.append("    @")
          .append(id)
          .append("\n    @")
          .append(gen)
          .append("(strategy = ")
          .append(strategy)
          .append(".IDENTITY)\n    private Long id;\n");
      for (Field f : e.fields()) {
        body.append('\n');
        if (f.type() == Type.REF) {
          // Lombok's toString, equals and hashCode leave related rows out: no walk through them.
          body.append("    @")
              .append(im.use("lombok.ToString"))
              .append(".Exclude\n    @")
              .append(im.use("lombok.EqualsAndHashCode"))
              .append(".Exclude\n    @")
              .append(im.use("jakarta.persistence.ManyToOne"))
              .append(f.required() ? "(optional = false)" : "")
              .append("\n    @")
              .append(im.use("jakarta.persistence.JoinColumn"))
              .append("(name = \"")
              .append(snake(f.name()))
              .append("_id\")\n");
        } else {
          if (f.type() == Type.ENUM) {
            body.append("    @")
                .append(im.use("jakarta.persistence.Enumerated"))
                .append('(')
                .append(im.use("jakarta.persistence.EnumType"))
                .append(".STRING)\n");
          }
          List<String> column = new ArrayList<>();
          if (f.required()) {
            column.add("nullable = false");
          }
          if (f.unique()) {
            column.add("unique = true");
          }
          if (f.type() == Type.TEXT) {
            column.add("length = 4000");
          }
          if (f.type() == Type.DECIMAL) {
            column.add("precision = 19");
            column.add("scale = 2");
          }
          if (!column.isEmpty()) {
            body.append("    @")
                .append(im.use("jakarta.persistence.Column"))
                .append('(')
                .append(String.join(", ", column))
                .append(")\n");
          }
        }
        body.append("    private ")
            .append(entityType(f))
            .append(' ')
            .append(f.name())
            .append(";\n");
      }
      String data = im.use("lombok.Data");
      String entityAnn = im.use("jakarta.persistence.Entity");
      String table = im.use("jakarta.persistence.Table");
      return header(pkg + ".model", im)
          + "/** A "
          + DomainModel.words(var).toLowerCase(java.util.Locale.ROOT)
          + ", stored in the "
          + snake(e.plural())
          + " table. */\n@"
          + data
          + "\n@"
          + entityAnn
          + "\n@"
          + table
          + "(name = \""
          + snake(e.plural())
          + "\")\npublic class "
          + name
          + " {\n\n"
          + body
          + "}\n";
    }

    // The field's Java type in the entity: a reference is the related entity.
    private String entityType(Field f) {
      return f.type() == Type.REF ? imports.model(pkg, f.refEntity()) : valueType(f);
    }

    // The field's Java type in a DTO: a reference is the related row's id.
    private String valueType(Field f) {
      return switch (f.type()) {
        case STRING, TEXT, EMAIL -> "String";
        case INT -> "Integer";
        case DECIMAL -> imports.use("java.math.BigDecimal");
        case BOOLEAN -> "Boolean";
        case DATE -> imports.use("java.time.LocalDate");
        case DATETIME -> imports.use("java.time.LocalDateTime");
        case ENUM -> imports.model(pkg, f.enumType());
        case REF -> "Long";
      };
    }

    // ── DTO ──
    String dto() {
      Imports im = fresh(name + "Dto");
      List<String> components = new ArrayList<>();
      components.add("Long id");
      for (Field f : e.fields()) {
        StringBuilder c = new StringBuilder();
        boolean text = f.type() == Type.STRING || f.type() == Type.EMAIL || f.type() == Type.TEXT;
        if (f.required()) {
          c.append('@')
              .append(im.use("jakarta.validation.constraints." + (text ? "NotBlank" : "NotNull")))
              .append(' ');
        }
        if (f.type() == Type.EMAIL) {
          c.append('@').append(im.use("jakarta.validation.constraints.Email")).append(' ');
        }
        if (text) {
          c.append('@')
              .append(im.use("jakarta.validation.constraints.Size"))
              .append("(max = ")
              .append(f.type() == Type.TEXT ? 4000 : 255)
              .append(") ");
        }
        if (f.positive()) {
          c.append('@').append(im.use("jakarta.validation.constraints.Positive")).append(' ');
        }
        if (f.notPast()) {
          c.append('@')
              .append(im.use("jakarta.validation.constraints.FutureOrPresent"))
              .append(' ');
        }
        c.append(valueType(f)).append(' ').append(dtoName(f));
        components.add(c.toString());
      }
      return header(pkg + ".dto", im)
          + "/** A "
          + DomainModel.words(var).toLowerCase(java.util.Locale.ROOT)
          + " as the API reads and writes it; id is null in a request to create one. */\n"
          + "public record "
          + name
          + "Dto(\n        "
          + String.join(",\n        ", components)
          + ") {}\n";
    }

    // ── Repository ──
    String repository() {
      Imports im = fresh(name + "Repository");
      String entity = im.model(pkg, name);
      StringBuilder methods = new StringBuilder();
      for (Field f : e.fields()) {
        if (f.unique()) {
          String cap = cap(f.name());
          String t = valueType(f);
          methods
              .append("\n    boolean existsBy")
              .append(cap)
              .append('(')
              .append(t)
              .append(' ')
              .append(f.name())
              .append(");\n\n    boolean existsBy")
              .append(cap)
              .append("AndIdNot(")
              .append(t)
              .append(' ')
              .append(f.name())
              .append(", Long id);\n");
        }
      }
      for (Field f : e.refs()) {
        methods
            .append("\n    boolean existsBy")
            .append(cap(f.name()))
            .append("Id(Long ")
            .append(f.name())
            .append("Id);\n");
      }
      String jpa = im.use("org.springframework.data.jpa.repository.JpaRepository");
      return header(pkg + ".repository", im)
          + "/** Reads and writes "
          + DomainModel.words(e.plural()).toLowerCase(java.util.Locale.ROOT)
          + ". */\npublic interface "
          + name
          + "Repository extends "
          + jpa
          + "<"
          + entity
          + ", Long> {\n"
          + methods
          + "}\n";
    }

    // ── Rules ──
    String rules() {
      Imports im = fresh(name + "Rules");
      String entity = im.model(pkg, name);
      String component = im.use("org.springframework.stereotype.Component");
      return header(pkg + ".service", im)
          + "/**\n * The business rules for a "
          + DomainModel.words(var).toLowerCase(java.util.Locale.ROOT)
          + ", checked before every save. To refuse a change, throw a ResponseStatusException"
          + "\n * (BAD_REQUEST or CONFLICT) with a message the user can read.\n */\n@"
          + component
          + "\npublic class "
          + name
          + "Rules {\n\n    /**\n     * Checks a "
          + DomainModel.words(var).toLowerCase(java.util.Locale.ROOT)
          + " before it is saved.\n     *\n     * @param before the stored one, or null when it is"
          + " being created\n     * @param after the one about to be saved\n     */\n"
          + "    public void check("
          + entity
          + " before, "
          + entity
          + " after) {\n        // No rules beyond the field checks.\n    }\n}\n";
    }

    // Other entities' repositories this service uses: its references' (to look them up) and its
    // children's (a row still referred to can't be deleted). Entity name → field name.
    private Map<String, String> otherRepos() {
      Map<String, String> repos = new LinkedHashMap<>();
      for (Field f : e.refs()) {
        if (!f.refEntity().equals(name)) {
          repos.putIfAbsent(f.refEntity(), DomainModel.camel(f.refEntity()) + "Repository");
        }
      }
      for (List<String> child : model.children(name)) {
        if (!child.get(0).equals(name)) {
          repos.putIfAbsent(child.get(0), DomainModel.camel(child.get(0)) + "Repository");
        }
      }
      return repos;
    }

    private String repoField(String entity) {
      return entity.equals(name) ? "repository" : DomainModel.camel(entity) + "Repository";
    }

    // ── Service ──
    String service() {
      Imports im = fresh(name + "Service");
      String entity = im.model(pkg, name);
      String dto = im.use(pkg + ".dto." + name + "Dto");
      String rse = im.use("org.springframework.web.server.ResponseStatusException");
      String status = im.use("org.springframework.http.HttpStatus");
      String list = im.use("java.util.List");
      String tx = im.use("org.springframework.transaction.annotation.Transactional");
      Map<String, String> others = otherRepos();
      StringBuilder fields = new StringBuilder();
      StringBuilder params = new StringBuilder();
      StringBuilder assigns = new StringBuilder();
      fields.append("    private final ").append(repoType(im, name)).append(" repository;\n");
      params.append(repoType(im, name)).append(" repository");
      assigns.append("        this.repository = repository;\n");
      for (Map.Entry<String, String> o : others.entrySet()) {
        fields
            .append("    private final ")
            .append(repoType(im, o.getKey()))
            .append(' ')
            .append(o.getValue())
            .append(";\n");
        params.append(", ").append(repoType(im, o.getKey())).append(' ').append(o.getValue());
        assigns
            .append("        this.")
            .append(o.getValue())
            .append(" = ")
            .append(o.getValue())
            .append(";\n");
      }
      String rules = im.use(pkg + ".service." + name + "Rules");
      fields.append("    private final ").append(rules).append(" rules;\n");
      params.append(", ").append(rules).append(" rules");
      assigns.append("        this.rules = rules;\n");
      String label = DomainModel.words(var).toLowerCase(java.util.Locale.ROOT);
      String plural = DomainModel.words(e.plural()).toLowerCase(java.util.Locale.ROOT);

      List<String> filterParams = e.refs().stream().map(f -> "Long " + f.name() + "Id").toList();
      StringBuilder filters = new StringBuilder();
      for (Field f : e.refs()) {
        filters
            .append("\n                .filter(e -> ")
            .append(f.name())
            .append("Id == null\n                        || e.get")
            .append(cap(f.name()))
            .append("() != null && ")
            .append(f.name())
            .append("Id.equals(e.get")
            .append(cap(f.name()))
            .append("().getId()))");
      }
      StringBuilder uniqueCreate = new StringBuilder();
      StringBuilder uniqueUpdate = new StringBuilder();
      for (Field f : e.fields()) {
        if (f.unique()) {
          String message =
              "\"A "
                  + label
                  + " with this "
                  + DomainModel.words(f.name()).toLowerCase(Locale.ROOT)
                  + " exists\"";
          uniqueCreate
              .append("        if (dto.")
              .append(f.name())
              .append("() != null && repository.existsBy")
              .append(cap(f.name()))
              .append("(dto.")
              .append(f.name())
              .append("())) {\n            throw new ")
              .append(rse)
              .append('(')
              .append(status)
              .append(".CONFLICT, ")
              .append(message)
              .append(");\n        }\n");
          uniqueUpdate
              .append("        if (dto.")
              .append(f.name())
              .append("() != null && repository.existsBy")
              .append(cap(f.name()))
              .append("AndIdNot(dto.")
              .append(f.name())
              .append("(), id)) {\n            throw new ")
              .append(rse)
              .append('(')
              .append(status)
              .append(".CONFLICT, ")
              .append(message)
              .append(");\n        }\n");
        }
      }
      StringBuilder childChecks = new StringBuilder();
      for (List<String> child : model.children(name)) {
        String childPlural =
            DomainModel.words(model.entityNamed(child.get(0)).plural())
                .toLowerCase(java.util.Locale.ROOT);
        childChecks
            .append("        if (")
            .append(repoField(child.get(0)))
            .append(".existsBy")
            .append(cap(child.get(1)))
            .append("Id(id)) {\n            throw new ")
            .append(rse)
            .append('(')
            .append(status)
            .append(".CONFLICT, \"This ")
            .append(label)
            .append(" still has ")
            .append(childPlural)
            .append("\");\n        }\n");
      }
      StringBuilder apply = new StringBuilder();
      for (Field f : e.fields()) {
        apply.append("        entity.set").append(cap(f.name())).append('(');
        if (f.type() == Type.REF) {
          String refLabel = DomainModel.words(DomainModel.camel(f.refEntity()));
          apply
              .append("dto.")
              .append(f.name())
              .append("Id() == null\n                ? null\n                : ")
              .append(repoField(f.refEntity()))
              .append(".findById(dto.")
              .append(f.name())
              .append("Id())\n                        .orElseThrow(() -> new ")
              .append(rse)
              .append("(\n                                ")
              .append(status)
              .append(".BAD_REQUEST, \"")
              .append(refLabel)
              .append(" \" + dto.")
              .append(f.name())
              .append("Id() + \" not found\"))");
        } else {
          apply.append("dto.").append(f.name()).append("()");
        }
        apply.append(");\n");
      }
      List<String> dtoArgs = new ArrayList<>();
      dtoArgs.add("entity.getId()");
      for (Field f : e.fields()) {
        dtoArgs.add(
            f.type() == Type.REF
                ? "entity.get"
                    + cap(f.name())
                    + "() == null ? null : entity.get"
                    + cap(f.name())
                    + "().getId()"
                : "entity.get" + cap(f.name()) + "()");
      }
      String service = im.use("org.springframework.stereotype.Service");
      return header(pkg + ".service", im)
          + "/** Lists, reads, creates, updates and deletes "
          + plural
          + ". */\n@"
          + service
          + "\n@"
          + tx
          + "\npublic class "
          + name
          + "Service {\n\n"
          + fields
          + "\n    public "
          + name
          + "Service(\n            "
          + params.toString().replace(", ", ",\n            ")
          + ") {\n"
          + assigns
          + "    }\n\n    /**\n     * The "
          + plural
          + (filterParams.isEmpty() ? "" : ", optionally only those of the given references")
          + ".\n     */\n    @"
          + tx
          + "(readOnly = true)\n    public "
          + list
          + "<"
          + dto
          + "> list("
          + String.join(", ", filterParams)
          + ") {\n        return repository.findAll().stream()"
          + filters
          + "\n                .map(this::toDto)\n                .toList();\n    }\n\n"
          + "    /** One "
          + label
          + "; 404 if there is none with this id. */\n    @"
          + tx
          + "(readOnly = true)\n    public "
          + dto
          + " get(Long id) {\n        return toDto(find(id));\n    }\n\n    /** Creates a "
          + label
          + ". */\n    public "
          + dto
          + " create("
          + dto
          + " dto) {\n"
          + uniqueCreate
          + "        "
          + entity
          + " entity = new "
          + entity
          + "();\n        apply(dto, entity);\n        rules.check(null, entity);\n"
          + "        return toDto(repository.save(entity));\n    }\n\n    /** Replaces a "
          + label
          + "'s fields; 404 if there is none with this id. */\n    public "
          + dto
          + " update(Long id, "
          + dto
          + " dto) {\n        "
          + entity
          + " before = find(id);\n"
          + uniqueUpdate
          + "        "
          + entity
          + " entity = new "
          + entity
          + "();\n        entity.setId(id);\n        apply(dto, entity);\n"
          + "        rules.check(before, entity);\n        return toDto(repository.save(entity));\n"
          + "    }\n\n    /** Deletes a "
          + label
          + "; 404 if there is none"
          + (childChecks.isEmpty() ? "" : ", 409 if other rows still refer to it")
          + ". */\n"
          + "    public void delete(Long id) {\n        "
          + entity
          + " entity = find(id);\n"
          + childChecks
          + "        repository.delete(entity);\n    }\n\n    /** The stored "
          + label
          + "; 404 if there is none with this id. */\n    public "
          + entity
          + " find(Long id) {\n        return repository\n                .findById(id)\n"
          + "                .orElseThrow(() -> new "
          + rse
          + "(\n                        "
          + status
          + ".NOT_FOUND, \""
          + DomainModel.words(var)
          + " \" + id + \" not found\"));\n    }\n\n    /** The "
          + label
          + " as the API shows it. */\n    public "
          + dto
          + " toDto("
          + entity
          + " entity) {\n        return new "
          + dto
          + "(\n                "
          + String.join(",\n                ", dtoArgs)
          + ");\n    }\n\n    private void apply("
          + dto
          + " dto, "
          + entity
          + " entity) {\n"
          + apply
          + "    }\n}\n";
    }

    private String repoType(Imports im, String entity) {
      return im.use(pkg + ".repository." + entity + "Repository");
    }

    // ── Controller ──
    String controller() {
      Imports im = fresh(name + "Controller");
      String dto = im.use(pkg + ".dto." + name + "Dto");
      String service = im.use(pkg + ".service." + name + "Service");
      String list = im.use("java.util.List");
      String valid = im.use("jakarta.validation.Valid");
      String status = im.use("org.springframework.http.HttpStatus");
      String path = "/api/" + DomainModel.kebab(e.plural());
      List<String> params = new ArrayList<>();
      List<String> args = new ArrayList<>();
      for (Field f : e.refs()) {
        params.add(
            "@"
                + im.use("org.springframework.web.bind.annotation.RequestParam")
                + "(name = \""
                + f.name()
                + "Id\", required = false) Long "
                + f.name()
                + "Id");
        args.add(f.name() + "Id");
      }
      String pv = im.use("org.springframework.web.bind.annotation.PathVariable");
      String body = im.use("org.springframework.web.bind.annotation.RequestBody");
      String rs = im.use("org.springframework.web.bind.annotation.ResponseStatus");
      String get = im.use("org.springframework.web.bind.annotation.GetMapping");
      String post = im.use("org.springframework.web.bind.annotation.PostMapping");
      String put = im.use("org.springframework.web.bind.annotation.PutMapping");
      String del = im.use("org.springframework.web.bind.annotation.DeleteMapping");
      String rest = im.use("org.springframework.web.bind.annotation.RestController");
      String mapping = im.use("org.springframework.web.bind.annotation.RequestMapping");
      return header(pkg + ".controller", im)
          + "/** The REST API for "
          + DomainModel.words(e.plural()).toLowerCase(java.util.Locale.ROOT)
          + " at "
          + path
          + ". */\n@"
          + rest
          + "\n@"
          + mapping
          + "(\""
          + path
          + "\")\npublic class "
          + name
          + "Controller {\n\n    private final "
          + service
          + " service;\n\n    public "
          + name
          + "Controller("
          + service
          + " service) {\n        this.service = service;\n    }\n\n    @"
          + get
          + "\n    public "
          + list
          + "<"
          + dto
          + "> list("
          + (params.isEmpty() ? "" : "\n            " + String.join(",\n            ", params))
          + ") {\n        return service.list("
          + String.join(", ", args)
          + ");\n    }\n\n    @"
          + get
          + "(\"/{id}\")\n    public "
          + dto
          + " get(@"
          + pv
          + "(\"id\") Long id) {\n        return service.get(id);\n    }\n\n    @"
          + post
          + "\n    @"
          + rs
          + "("
          + status
          + ".CREATED)\n    public "
          + dto
          + " create(@"
          + valid
          + " @"
          + body
          + " "
          + dto
          + " dto) {\n        return service.create(dto);\n    }\n\n    @"
          + put
          + "(\"/{id}\")\n    public "
          + dto
          + " update(@"
          + pv
          + "(\"id\") Long id, @"
          + valid
          + " @"
          + body
          + " "
          + dto
          + " dto) {\n        return service.update(id, dto);\n    }\n\n    @"
          + del
          + "(\"/{id}\")\n    @"
          + rs
          + "("
          + status
          + ".NO_CONTENT)\n    public void delete(@"
          + pv
          + "(\"id\") Long id) {\n        service.delete(id);\n    }\n}\n";
    }

    // ── Sample values for tests ──

    // A Java expression for the field's value in the n-th sample row (as the DTO holds it).
    private String sample(Field f, int n) {
      return switch (f.type()) {
        case STRING -> "\"" + DomainModel.words(f.name()) + " " + n + "\"";
        case TEXT -> "\"" + DomainModel.words(f.name()) + " text " + n + "\"";
        case EMAIL -> "\"" + var.toLowerCase(java.util.Locale.ROOT) + n + "@example.com\"";
        case INT -> String.valueOf(n);
        case DECIMAL -> imports.use("java.math.BigDecimal") + ".valueOf(" + n + "5, 1)";
        case BOOLEAN -> n % 2 == 1 ? "true" : "false";
        case DATE -> imports.use("java.time.LocalDate") + ".now().plusDays(" + n + ")";
        case DATETIME ->
            imports.use("java.time.LocalDateTime") + ".now().plusDays(" + n + ").withNano(0)";
        case ENUM -> imports.model(pkg, f.enumType()) + "." + f.values().get(0);
        case REF -> n + "L";
      };
    }

    // ── Service test ──
    String serviceTest() {
      Imports im = fresh(name + "ServiceTest");
      String entity = im.model(pkg, name);
      String dto = im.use(pkg + ".dto." + name + "Dto");
      String rules = im.use(pkg + ".service." + name + "Rules");
      String rse = im.use("org.springframework.web.server.ResponseStatusException");
      String mock = im.use("org.mockito.Mock");
      String list = im.use("java.util.List");
      String optional = im.use("java.util.Optional");
      im.statik("org.assertj.core.api.Assertions.assertThat");
      im.statik("org.assertj.core.api.Assertions.assertThatThrownBy");
      im.statik("org.mockito.ArgumentMatchers.any");
      im.statik("org.mockito.ArgumentMatchers.isNull");
      im.statik("org.mockito.Mockito.verify");
      im.statik("org.mockito.Mockito.when");
      Map<String, String> others = otherRepos();
      StringBuilder mocks = new StringBuilder();
      mocks
          .append("    @")
          .append(mock)
          .append(' ')
          .append(repoType(im, name))
          .append(" repository;\n");
      others.forEach(
          (ent, field) ->
              mocks
                  .append("    @")
                  .append(mock)
                  .append(' ')
                  .append(repoType(im, ent))
                  .append(' ')
                  .append(field)
                  .append(";\n"));
      mocks.append("    @").append(mock).append(' ').append(rules).append(" rules;\n");
      String ctorArgs =
          "repository"
              + others.values().stream().map(v -> ", " + v).collect(Collectors.joining())
              + ", rules";

      StringBuilder entityBody = new StringBuilder();
      entityBody
          .append("        ")
          .append(entity)
          .append(" entity = new ")
          .append(entity)
          .append("();\n        entity.setId(id);\n");
      for (Field f : e.fields()) {
        if (f.type() == Type.REF) {
          String refType = im.model(pkg, f.refEntity());
          String v = f.name() + "Ref";
          entityBody
              .append("        ")
              .append(refType)
              .append(' ')
              .append(v)
              .append(" = new ")
              .append(refType)
              .append("();\n        ")
              .append(v)
              .append(".setId(1L);\n        entity.set")
              .append(cap(f.name()))
              .append('(')
              .append(v)
              .append(");\n");
        } else {
          entityBody
              .append("        entity.set")
              .append(cap(f.name()))
              .append('(')
              .append(sample(f, 1))
              .append(");\n");
        }
      }
      List<String> dtoArgs = new ArrayList<>();
      dtoArgs.add("null");
      for (Field f : e.fields()) {
        dtoArgs.add(sample(f, 1));
      }
      StringBuilder refStubs = new StringBuilder();
      Set<String> stubbed = new TreeSet<>();
      for (Field f : e.refs()) {
        if (stubbed.add(f.refEntity())) {
          String refType = im.model(pkg, f.refEntity());
          refStubs
              .append("        when(")
              .append(repoField(f.refEntity()))
              .append(".findById(1L)).thenReturn(")
              .append(optional)
              .append(".of(new ")
              .append(refType)
              .append("()));\n");
        }
      }
      String answer =
          "        when(repository.save(any("
              + entity
              + ".class))).thenAnswer(call -> {\n            "
              + entity
              + " saved = call.getArgument(0);\n            if (saved.getId() == null) {\n"
              + "                saved.setId(1L);\n            }\n            return saved;\n"
              + "        });\n";
      String nulls = e.refs().stream().map(f -> "null").collect(Collectors.joining(", "));
      StringBuilder tests = new StringBuilder();
      tests.append(
          test(
              "listsAll",
              "        when(repository.findAll()).thenReturn("
                  + list
                  + ".of(entity(1L)));\n\n        assertThat(service.list("
                  + nulls
                  + ")).extracting("
                  + dto
                  + "::id).containsExactly(1L);\n"));
      for (int i = 0; i < e.refs().size(); i++) {
        Field f = e.refs().get(i);
        List<String> match = new ArrayList<>();
        List<String> miss = new ArrayList<>();
        for (int j = 0; j < e.refs().size(); j++) {
          match.add(j == i ? "1L" : "null");
          miss.add(j == i ? "2L" : "null");
        }
        tests.append(
            test(
                "listsBy" + cap(f.name()),
                "        when(repository.findAll()).thenReturn("
                    + list
                    + ".of(entity(1L)));\n\n        assertThat(service.list("
                    + String.join(", ", match)
                    + ")).hasSize(1);\n        assertThat(service.list("
                    + String.join(", ", miss)
                    + ")).isEmpty();\n"));
      }
      tests.append(
          test(
              "getsOne",
              "        when(repository.findById(1L)).thenReturn("
                  + optional
                  + ".of(entity(1L)));\n\n        assertThat(service.get(1L).id()).isEqualTo(1L);\n"));
      tests.append(
          test(
              "getMissingIsNotFound",
              "        when(repository.findById(9L)).thenReturn("
                  + optional
                  + ".empty());\n\n        assertThatThrownBy(() -> service.get(9L))\n"
                  + "                .isInstanceOf("
                  + rse
                  + ".class)\n                .hasMessageContaining(\"404\");\n"));
      tests.append(
          test(
              "creates",
              refStubs
                  + answer
                  + "\n        "
                  + dto
                  + " created = service.create(dto());\n\n"
                  + "        assertThat(created.id()).isEqualTo(1L);\n"
                  + "        verify(rules).check(isNull(), any("
                  + entity
                  + ".class));\n"));
      for (Field f : e.fields()) {
        if (f.unique()) {
          tests.append(
              test(
                  "createRejectsDuplicate" + cap(f.name()),
                  "        when(repository.existsBy"
                      + cap(f.name())
                      + "("
                      + sample(f, 1)
                      + ")).thenReturn(true);\n\n        assertThatThrownBy(() ->"
                      + " service.create(dto()))\n                .isInstanceOf("
                      + rse
                      + ".class)\n                .hasMessageContaining(\"409\");\n"));
          tests.append(
              test(
                  "updateRejectsDuplicate" + cap(f.name()),
                  "        when(repository.findById(1L)).thenReturn("
                      + optional
                      + ".of(entity(1L)));\n        when(repository.existsBy"
                      + cap(f.name())
                      + "AndIdNot("
                      + sample(f, 1)
                      + ", 1L)).thenReturn(true);\n\n        assertThatThrownBy(() ->"
                      + " service.update(1L, dto()))\n                .isInstanceOf("
                      + rse
                      + ".class)\n                .hasMessageContaining(\"409\");\n"));
        }
      }
      if (!e.refs().isEmpty()) {
        Field first = e.refs().get(0);
        tests.append(
            test(
                "createWithMissing" + cap(first.name()) + "IsBadRequest",
                "        when("
                    + repoField(first.refEntity())
                    + ".findById(1L)).thenReturn("
                    + optional
                    + ".empty());\n\n        assertThatThrownBy(() -> service.create(dto()))\n"
                    + "                .isInstanceOf("
                    + rse
                    + ".class)\n                .hasMessageContaining(\"400\");\n"));
      }
      tests.append(
          test(
              "updates",
              "        when(repository.findById(1L)).thenReturn("
                  + optional
                  + ".of(entity(1L)));\n"
                  + refStubs
                  + answer
                  + "\n        assertThat(service.update(1L, dto()).id()).isEqualTo(1L);\n"
                  + "        verify(rules).check(any("
                  + entity
                  + ".class), any("
                  + entity
                  + ".class));\n"));
      tests.append(
          test(
              "updateMissingIsNotFound",
              "        when(repository.findById(9L)).thenReturn("
                  + optional
                  + ".empty());\n\n        assertThatThrownBy(() -> service.update(9L, dto()))\n"
                  + "                .isInstanceOf("
                  + rse
                  + ".class)\n                .hasMessageContaining(\"404\");\n"));
      tests.append(
          test(
              "deletes",
              "        "
                  + entity
                  + " entity = entity(1L);\n        when(repository.findById(1L)).thenReturn("
                  + optional
                  + ".of(entity));\n\n        service.delete(1L);\n\n"
                  + "        verify(repository).delete(entity);\n"));
      List<List<String>> children = model.children(name);
      if (!children.isEmpty()) {
        List<String> child = children.get(0);
        tests.append(
            test(
                "deleteStillReferredToIsConflict",
                "        when(repository.findById(1L)).thenReturn("
                    + optional
                    + ".of(entity(1L)));\n        when("
                    + repoField(child.get(0))
                    + ".existsBy"
                    + cap(child.get(1))
                    + "Id(1L)).thenReturn(true);\n\n        assertThatThrownBy(() ->"
                    + " service.delete(1L))\n                .isInstanceOf("
                    + rse
                    + ".class)\n                .hasMessageContaining(\"409\");\n"));
      }
      tests.append(
          test(
              "deleteMissingIsNotFound",
              "        when(repository.findById(9L)).thenReturn("
                  + optional
                  + ".empty());\n\n        assertThatThrownBy(() -> service.delete(9L))\n"
                  + "                .isInstanceOf("
                  + rse
                  + ".class)\n                .hasMessageContaining(\"404\");\n"));
      String ext = im.use("org.junit.jupiter.api.extension.ExtendWith");
      String mockito = im.use("org.mockito.junit.jupiter.MockitoExtension");
      String before = im.use("org.junit.jupiter.api.BeforeEach");
      String head = header(pkg + ".service", im);
      return head
          + "@"
          + ext
          + "("
          + mockito
          + ".class)\nclass "
          + name
          + "ServiceTest {\n\n"
          + mocks
          + "\n    private "
          + name
          + "Service service;\n\n    @"
          + before
          + "\n    void setUp() {\n        service = new "
          + name
          + "Service("
          + ctorArgs
          + ");\n    }\n\n    private "
          + entity
          + " entity(Long id) {\n"
          + entityBody
          + "        return entity;\n    }\n\n    private "
          + dto
          + " dto() {\n        return new "
          + dto
          + "(\n                "
          + String.join(",\n                ", dtoArgs)
          + ");\n    }\n"
          + tests
          + "}\n";
    }

    private String test(String method, String body) {
      imports.use("org.junit.jupiter.api.Test");
      return "\n    @Test\n    void " + method + "() {\n" + body + "    }\n";
    }

    // ── Controller test ──
    String controllerTest() {
      Imports im = fresh(name + "ControllerTest");
      String dto = im.use(pkg + ".dto." + name + "Dto");
      String service = im.use(pkg + ".service." + name + "Service");
      String rse = im.use("org.springframework.web.server.ResponseStatusException");
      String status = im.use("org.springframework.http.HttpStatus");
      String list = im.use("java.util.List");
      String mvc = im.use("org.springframework.test.web.servlet.MockMvc");
      String mapper = im.use("tools.jackson.databind.ObjectMapper");
      String auto = im.use("org.springframework.beans.factory.annotation.Autowired");
      String bean = im.use("org.springframework.test.context.bean.override.mockito.MockitoBean");
      String webMvc = im.use("org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest");
      String json = im.use("org.springframework.http.MediaType") + ".APPLICATION_JSON";
      im.statik("org.mockito.ArgumentMatchers.any");
      im.statik("org.mockito.ArgumentMatchers.eq");
      im.statik("org.mockito.Mockito.verify");
      im.statik("org.mockito.Mockito.when");
      for (String m : List.of("get", "post", "put", "delete")) {
        im.statik("org.springframework.test.web.servlet.request.MockMvcRequestBuilders." + m);
      }
      im.statik("org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath");
      im.statik("org.springframework.test.web.servlet.result.MockMvcResultMatchers.status");
      String path = "/api/" + DomainModel.kebab(e.plural());
      List<String> dtoArgs = new ArrayList<>();
      dtoArgs.add("id");
      for (Field f : e.fields()) {
        dtoArgs.add(sample(f, 1));
      }
      String nulls = e.refs().stream().map(f -> "null").collect(Collectors.joining(", "));
      StringBuilder tests = new StringBuilder();
      tests.append(
          test(
              "lists",
              "        when(service.list("
                  + nulls
                  + ")).thenReturn("
                  + list
                  + ".of(dto(1L)));\n\n        mvc.perform(get(\""
                  + path
                  + "\"))\n                .andExpect(status().isOk())\n"
                  + "                .andExpect(jsonPath(\"$[0].id\").value(1));\n"));
      if (!e.refs().isEmpty()) {
        List<String> args = new ArrayList<>();
        for (int i = 0; i < e.refs().size(); i++) {
          args.add(i == 0 ? "eq(1L)" : "any()");
        }
        tests.append(
            test(
                "listsBy" + cap(e.refs().get(0).name()),
                "        when(service.list("
                    + String.join(", ", args)
                    + ")).thenReturn("
                    + list
                    + ".of(dto(1L)));\n\n        mvc.perform(get(\""
                    + path
                    + "\").param(\""
                    + e.refs().get(0).name()
                    + "Id\", \"1\"))\n                .andExpect(status().isOk())\n"
                    + "                .andExpect(jsonPath(\"$[0].id\").value(1));\n"));
      }
      tests.append(
          test(
              "getsOne",
              "        when(service.get(1L)).thenReturn(dto(1L));\n\n        mvc.perform(get(\""
                  + path
                  + "/1\"))\n                .andExpect(status().isOk())\n"
                  + "                .andExpect(jsonPath(\"$.id\").value(1));\n"));
      tests.append(
          test(
              "getMissingIsNotFound",
              "        when(service.get(9L))\n                .thenThrow(new "
                  + rse
                  + "("
                  + status
                  + ".NOT_FOUND, \"Not here\"));\n\n        mvc.perform(get(\""
                  + path
                  + "/9\"))\n                .andExpect(status().isNotFound())\n"
                  + "                .andExpect(jsonPath(\"$.message\").value(\"Not here\"));\n"));
      tests.append(
          test(
              "creates",
              "        when(service.create(any("
                  + dto
                  + ".class))).thenReturn(dto(1L));\n\n        mvc.perform(post(\""
                  + path
                  + "\")\n                        .contentType("
                  + json
                  + ")\n                        .content(json.writeValueAsString(dto(null))))\n"
                  + "                .andExpect(status().isCreated())\n"
                  + "                .andExpect(jsonPath(\"$.id\").value(1));\n"));
      if (e.fields().stream().anyMatch(Field::required)) {
        tests.append(
            test(
                "createInvalidIsBadRequest",
                "        mvc.perform(post(\""
                    + path
                    + "\").contentType("
                    + json
                    + ").content(\"{}\"))\n"
                    + "                .andExpect(status().isBadRequest())\n"
                    + "                .andExpect(jsonPath(\"$.status\").value(400));\n"));
      }
      tests.append(
          test(
              "updates",
              "        when(service.update(eq(1L), any("
                  + dto
                  + ".class))).thenReturn(dto(1L));\n\n        mvc.perform(put(\""
                  + path
                  + "/1\")\n                        .contentType("
                  + json
                  + ")\n                        .content(json.writeValueAsString(dto(1L))))\n"
                  + "                .andExpect(status().isOk())\n"
                  + "                .andExpect(jsonPath(\"$.id\").value(1));\n"));
      tests.append(
          test(
              "deletes",
              "        mvc.perform(delete(\""
                  + path
                  + "/1\")).andExpect(status().isNoContent());\n\n"
                  + "        verify(service).delete(1L);\n"));
      String head = header(pkg + ".controller", im);
      return head
          + "@"
          + webMvc
          + "("
          + name
          + "Controller.class)\nclass "
          + name
          + "ControllerTest {\n\n    @"
          + auto
          + "\n    private "
          + mvc
          + " mvc;\n\n    @"
          + auto
          + "\n    private "
          + mapper
          + " json;\n\n    @"
          + bean
          + "\n    private "
          + service
          + " service;\n\n    private "
          + dto
          + " dto(Long id) {\n        return new "
          + dto
          + "(\n                "
          + String.join(",\n                ", dtoArgs)
          + ");\n    }\n"
          + tests.toString().replace("void ", "void ").replace("() {\n", "() throws Exception {\n")
          + "}\n";
    }
  }

  // ── Shared files ──────────────────────────────────────────────────────────

  private static String enumType(String pkg, DomainModel.EnumType e) {
    return "package "
        + pkg
        + ".model;\n\n/** The values of "
        + DomainModel.words(DomainModel.camel(e.name())).toLowerCase(java.util.Locale.ROOT)
        + ". */\npublic enum "
        + e.name()
        + " {\n    "
        + String.join(",\n    ", e.values())
        + "\n}\n";
  }

  private static String exceptionHandler(String pkg) {
    return """
        package %s.exception;

        import java.util.stream.Collectors;
        import org.springframework.dao.DataIntegrityViolationException;
        import org.springframework.http.HttpStatus;
        import org.springframework.http.ResponseEntity;
        import org.springframework.http.converter.HttpMessageNotReadableException;
        import org.springframework.web.bind.MethodArgumentNotValidException;
        import org.springframework.web.bind.annotation.ExceptionHandler;
        import org.springframework.web.bind.annotation.RestControllerAdvice;
        import org.springframework.web.server.ResponseStatusException;

        /** Turns the API's errors into {"status": 404, "message": "..."} JSON. */
        @RestControllerAdvice
        public class ApiExceptionHandler {

            /**
             * An error as the API returns it.
             *
             * @param status the HTTP status
             * @param message what went wrong, for the user
             */
            public record ApiError(int status, String message) {}

            @ExceptionHandler(ResponseStatusException.class)
            public ResponseEntity<ApiError> status(ResponseStatusException e) {
                int status = e.getStatusCode().value();
                String message = e.getReason() == null ? e.getMessage() : e.getReason();
                return ResponseEntity.status(status).body(new ApiError(status, message));
            }

            @ExceptionHandler(MethodArgumentNotValidException.class)
            public ResponseEntity<ApiError> invalid(MethodArgumentNotValidException e) {
                String message = e.getBindingResult().getFieldErrors().stream()
                        .map(f -> f.getField() + " " + f.getDefaultMessage())
                        .sorted()
                        .collect(Collectors.joining("; "));
                return ResponseEntity.badRequest().body(new ApiError(400, message));
            }

            @ExceptionHandler(HttpMessageNotReadableException.class)
            public ResponseEntity<ApiError> unreadable(HttpMessageNotReadableException e) {
                return ResponseEntity.badRequest()
                        .body(new ApiError(400, "The request body is not valid for this resource"));
            }

            @ExceptionHandler(DataIntegrityViolationException.class)
            public ResponseEntity<ApiError> conflict(DataIntegrityViolationException e) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ApiError(409, "The change conflicts with other data"));
            }
        }
        """
        .formatted(pkg);
  }

  private static String exceptionHandlerTest(String pkg) {
    return """
        package %s.exception;

        import static org.assertj.core.api.Assertions.assertThat;

        import org.junit.jupiter.api.Test;
        import org.springframework.dao.DataIntegrityViolationException;
        import org.springframework.http.HttpStatus;
        import org.springframework.http.converter.HttpMessageNotReadableException;
        import org.springframework.mock.http.MockHttpInputMessage;
        import org.springframework.web.server.ResponseStatusException;

        class ApiExceptionHandlerTest {

            private final ApiExceptionHandler handler = new ApiExceptionHandler();

            @Test
            void statusKeepsTheReason() {
                var answer = handler.status(new ResponseStatusException(HttpStatus.CONFLICT, "Taken"));
                assertThat(answer.getStatusCode().value()).isEqualTo(409);
                assertThat(answer.getBody().message()).isEqualTo("Taken");
            }

            @Test
            void statusWithoutReason() {
                var answer = handler.status(new ResponseStatusException(HttpStatus.NOT_FOUND));
                assertThat(answer.getBody().status()).isEqualTo(404);
            }

            @Test
            void unreadableIsBadRequest() {
                var answer = handler.unreadable(
                        new HttpMessageNotReadableException("x", new MockHttpInputMessage(new byte[0])));
                assertThat(answer.getStatusCode().value()).isEqualTo(400);
            }

            @Test
            void integrityIsConflict() {
                var answer = handler.conflict(new DataIntegrityViolationException("x"));
                assertThat(answer.getStatusCode().value()).isEqualTo(409);
            }
        }
        """
        .formatted(pkg);
  }

  private static String seeder(DomainModel model, String pkg) {
    Imports im = new Imports(Set.of("DataSeeder"));
    StringBuilder fields = new StringBuilder();
    StringBuilder params = new StringBuilder();
    StringBuilder assigns = new StringBuilder();
    StringBuilder run = new StringBuilder();
    String list = im.use("java.util.List");
    String arrayList = im.use("java.util.ArrayList");
    Set<String> seeded = new TreeSet<>();
    for (Entity e : model.entities()) {
      String repo = DomainModel.camel(e.name()) + "Repository";
      String repoType = im.use(pkg + ".repository." + e.name() + "Repository");
      String type = im.use(pkg + ".model." + e.name());
      fields.append("    private final ").append(repoType).append(' ').append(repo).append(";\n");
      params
          .append(params.isEmpty() ? "" : ",\n            ")
          .append(repoType)
          .append(' ')
          .append(repo);
      assigns.append("        this.").append(repo).append(" = ").append(repo).append(";\n");
      String rows = DomainModel.camel(e.plural());
      run.append("        ")
          .append(list)
          .append('<')
          .append(type)
          .append("> ")
          .append(rows)
          .append(" = new ")
          .append(arrayList)
          .append("<>();\n        for (int i = 1; i <= ROWS; i++) {\n            ")
          .append(type)
          .append(" row = new ")
          .append(type)
          .append("();\n");
      for (Field f : e.fields()) {
        String value = seedValue(im, pkg, e, f, seeded);
        if (value != null) {
          run.append("            row.set")
              .append(cap(f.name()))
              .append('(')
              .append(value)
              .append(");\n");
        }
      }
      run.append("            ")
          .append(rows)
          .append(".add(")
          .append(repo)
          .append(".save(row));\n        }\n");
      seeded.add(e.name());
    }
    String first = DomainModel.camel(model.entities().get(0).name()) + "Repository";
    String runner = im.use("org.springframework.boot.CommandLineRunner");
    String component = im.use("org.springframework.stereotype.Component");
    return header(pkg + ".config", im)
        + "/** Seeds a few rows of every entity when the database starts empty. */\n@"
        + component
        + "\npublic class DataSeeder implements "
        + runner
        + " {\n\n    private static final int ROWS = 3;\n\n"
        + fields
        + "\n    public DataSeeder(\n            "
        + params
        + ") {\n"
        + assigns
        + "    }\n\n    @Override\n    public void run(String... args) {\n        if ("
        + first
        + ".count() > 0) {\n            return;\n        }\n"
        + run
        + "    }\n}\n";
  }

  // The i-th seed row's value of a field, or null to leave it unset (a reference to an entity
  // seeded later).
  private static @Nullable String seedValue(
      Imports im, String pkg, Entity e, Field f, Set<String> seeded) {
    String words = DomainModel.words(f.name());
    return switch (f.type()) {
      case STRING ->
          f.name().equals(e.label())
              ? "\"" + DomainModel.words(DomainModel.camel(e.name())) + " \" + i"
              : "\"" + words + " \" + i";
      case TEXT ->
          "\""
              + words
              + " for "
              + DomainModel.words(DomainModel.camel(e.name())).toLowerCase(Locale.ROOT)
              + " \" + i";
      case EMAIL ->
          "\"" + DomainModel.camel(e.name()).toLowerCase(Locale.ROOT) + "\" + i + \"@example.com\"";
      case INT -> "i";
      case DECIMAL -> im.use("java.math.BigDecimal") + ".valueOf(i * 10L + 5, 1)";
      case BOOLEAN -> "i % 2 == 1";
      case DATE -> im.use("java.time.LocalDate") + ".now().plusDays(i)";
      case DATETIME ->
          im.use("java.time.LocalDateTime")
              + ".now().plusDays(i).withHour(9).withMinute(0).withSecond(0).withNano(0)";
      case ENUM -> {
        String t = im.use(pkg + ".model." + f.enumType());
        yield t + ".values()[(i - 1) % " + t + ".values().length]";
      }
      case REF -> {
        if (!seeded.contains(f.refEntity())) {
          yield null;
        }
        String rows = DomainModel.camel(DomainModel.plural(f.refEntity()));
        yield rows + ".get((i - 1) % " + rows + ".size())";
      }
    };
  }

  // ── Helpers ───────────────────────────────────────────────────────────────

  private static String cap(String s) {
    return Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  /** camelCase → snake_case, for table and column names. */
  static String snake(String camel) {
    return DomainModel.kebab(camel).replace('-', '_');
  }

  private static String header(String pkg, Imports im) {
    return "package " + pkg + ";\n\n" + im.block(pkg) + "\n";
  }

  /**
   * A Java file's imports: a class whose simple name another type in the file already uses (an
   * entity named {@code Column}, an enum named {@code EnumType}) is written fully qualified.
   */
  static final class Imports {
    private final Set<String> taken;
    private final Set<String> classes = new TreeSet<>();
    private final Set<String> statics = new TreeSet<>();
    private final Map<String, String> used = new LinkedHashMap<>();

    Imports(Set<String> taken) {
      this.taken = new TreeSet<>(taken);
    }

    /**
     * The name to write for a class: its simple name, imported, unless that name is taken.
     *
     * @param fqn the fully qualified name
     * @return what to write
     */
    String use(String fqn) {
      String simple = fqn.substring(fqn.lastIndexOf('.') + 1);
      String known = used.get(simple);
      if (known != null) {
        return known.equals(fqn) ? simple : fqn;
      }
      String pkg = fqn.substring(0, fqn.lastIndexOf('.'));
      if (taken.contains(simple) && !isModel(fqn)) {
        return fqn;
      }
      used.put(simple, fqn);
      if (!"java.lang".equals(pkg)) {
        classes.add(fqn);
      }
      return simple;
    }

    // A model type: an entity or enum, which takes its own simple name.
    private boolean isModel(String fqn) {
      return fqn.contains(".model.")
          || fqn.contains(".dto.")
          || fqn.contains(".repository.")
          || fqn.contains(".service.")
          || fqn.contains(".controller.");
    }

    /**
     * A model class (entity or enum) of the app.
     *
     * @param pkg the base package
     * @param simple its name
     * @return what to write
     */
    String model(String pkg, String simple) {
      return use(pkg + ".model." + simple);
    }

    void statik(String member) {
      statics.add(member);
    }

    String block(String filePackage) {
      StringBuilder sb = new StringBuilder();
      statics.forEach(s -> sb.append("import static ").append(s).append(";\n"));
      List<String> others =
          classes.stream()
              .filter(i -> !i.substring(0, i.lastIndexOf('.')).equals(filePackage))
              .toList();
      if (!statics.isEmpty() && !others.isEmpty()) {
        sb.append('\n');
      }
      others.forEach(i -> sb.append("import ").append(i).append(";\n"));
      return sb.toString();
    }
  }

  private static String dtoName(Field f) {
    return f.type() == Type.REF ? f.name() + "Id" : f.name();
  }
}
