package com.shoplab.template.architecture;

import static com.shoplab.template.architecture.ReactivePersistenceArchitectureRules.noJdbcOutsideFlyway;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.shoplab.template.architecture.violations.BlockingCalls;
import com.shoplab.template.architecture.violations.ModuleSchemaMigrator;
import com.shoplab.template.architecture.violations.UsesBlockingCalls;
import com.shoplab.template.architecture.violations.UsesJavaSql;
import com.shoplab.template.architecture.violations.UsesJavaxSql;
import com.shoplab.template.architecture.violations.UsesJdbcClient;
import com.shoplab.template.architecture.violations.UsesJdbcTemplate;
import com.shoplab.template.architecture.violations.flyway.AllowedFlywayConfig;
import com.shoplab.template.architecture.violations.transitional.DatabaseConfig;
import com.shoplab.template.architecture.violations.transitional.LegacyJdbcAdapter;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

/**
 * The rule of the reactive persistence, against the production code of the template and against fixtures that prove
 * it fails when it must and passes when it must: every allowed case has its forbidden twin.
 */
class ReactivePersistenceArchitectureTest {

    private static final List<String> TRANSITIONAL_PACKAGES = List.of("..transitional..");
    private static final List<String> TRANSITIONAL_CLASSES = List.of("DatabaseConfig");

    private static JavaClasses fixtures(Class<?>... classes) {
        JavaClasses imported = new ClassFileImporter().importClasses(classes);
        assertThat(imported).as("the fixtures were imported").hasSize(classes.length);
        return imported;
    }

    @Test
    @DisplayName("El código de producción no usa JDBC ni BlockingCalls y no tiene exclusiones transitorias")
    void productionCodeHasNoJdbcAndNoTransitionalException() {
        JavaClasses production = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.shoplab.template");

        assertThat(production).as("production classes").isNotEmpty();
        noJdbcOutsideFlyway().check(production);
    }

    @ParameterizedTest(name = "{0} falla")
    @ValueSource(classes = {UsesJavaSql.class, UsesJavaxSql.class, UsesJdbcTemplate.class, UsesJdbcClient.class,
            UsesBlockingCalls.class, BlockingCalls.class})
    void failsForEveryForbiddenCase(Class<?> forbidden) {
        JavaClasses classes = fixtures(forbidden);

        assertThatThrownBy(() -> noJdbcOutsideFlyway().check(classes)).isInstanceOf(AssertionError.class);
    }

    @Test
    void failsForAClassThatDependsOnBlockingCallsWhateverTheClassItDependsOn() {
        JavaClasses classes = fixtures(UsesBlockingCalls.class, BlockingCalls.class);

        assertThatThrownBy(() -> noJdbcOutsideFlyway().check(classes))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining(UsesBlockingCalls.class.getSimpleName());
    }

    @Test
    void letsFlywayAndTheModuleSchemaMigratorUseJdbc() {
        JavaClasses classes = fixtures(AllowedFlywayConfig.class, ModuleSchemaMigrator.class);

        assertThatCode(() -> noJdbcOutsideFlyway().check(classes)).doesNotThrowAnyException();
    }

    @Test
    void failsForTheSameDataSourceOutsideFlyway() {
        JavaClasses classes = fixtures(UsesJavaxSql.class);

        assertThatThrownBy(() -> noJdbcOutsideFlyway().check(classes)).isInstanceOf(AssertionError.class);
    }

    @Test
    void letsTheTransitionalClassesUseJdbcWhileBothModesCoexist() {
        JavaClasses classes = fixtures(LegacyJdbcAdapter.class, DatabaseConfig.class);

        assertThatCode(() -> noJdbcOutsideFlyway(TRANSITIONAL_PACKAGES, TRANSITIONAL_CLASSES).check(classes))
                .doesNotThrowAnyException();
    }

    @ParameterizedTest(name = "{0} falla sin exclusiones transitorias")
    @ValueSource(classes = {LegacyJdbcAdapter.class, DatabaseConfig.class})
    void failsForTheTransitionalClassesOnceJdbcIsRetired(Class<?> transitional) {
        JavaClasses classes = fixtures(transitional);

        assertThatThrownBy(() -> noJdbcOutsideFlyway().check(classes)).isInstanceOf(AssertionError.class);
    }

    @Test
    void excludesAClassByItsNameAloneAndAPackageByItsPatternAlone() {
        JavaClasses config = fixtures(DatabaseConfig.class);
        JavaClasses adapter = fixtures(LegacyJdbcAdapter.class);

        // No package, only the name: DatabaseConfig passes and the adapter, which is in a package, does not.
        assertThatCode(() -> noJdbcOutsideFlyway(List.of(), TRANSITIONAL_CLASSES).check(config))
                .doesNotThrowAnyException();
        assertThatThrownBy(() -> noJdbcOutsideFlyway(List.of(), TRANSITIONAL_CLASSES).check(adapter))
                .isInstanceOf(AssertionError.class);

        // Nothing at all: neither of them passes.
        assertThatThrownBy(() -> noJdbcOutsideFlyway(List.of(), List.of()).check(config))
                .isInstanceOf(AssertionError.class);
        assertThatThrownBy(() -> noJdbcOutsideFlyway(List.of(), List.of()).check(adapter))
                .isInstanceOf(AssertionError.class);

        // Only the package: the adapter passes and DatabaseConfig, which is in that package, passes with it.
        assertThatCode(() -> noJdbcOutsideFlyway(TRANSITIONAL_PACKAGES, List.of()).check(adapter))
                .doesNotThrowAnyException();
    }

    @Test
    void doesNotLetTheTransitionalExceptionsHideAForbiddenCaseOutsideOfThem() {
        JavaClasses classes = fixtures(UsesJdbcTemplate.class);

        assertThatThrownBy(() -> noJdbcOutsideFlyway(TRANSITIONAL_PACKAGES, TRANSITIONAL_CLASSES).check(classes))
                .isInstanceOf(AssertionError.class);
    }
}
