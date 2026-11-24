/*
 * DocPolicy: the little language for the Agentic Document Extraction system.
 *
 * A policy file says, for one document type, which fields to extract (with labels, an
 * optional value pattern and the tools the agent may use), how much each document may cost,
 * how confident extraction must be, and which business rules to check afterwards.
 *
 *   policy invoice_standard for INVOICE {
 *       budget 12;  threshold 0.8;
 *       field total : money label "Total", "Amount Due" using keyword, layout;
 *       rule "R06 high value" when total > 500000 then escalate "Needs manager approval";
 *   }
 *
 * Operator precedence (highest first): unary minus, * /, + -, comparisons, not, and, or.
 */
grammar DocPolicy;

// ----------------------------------------------------------------- parser rules

program     : policy* EOF ;

policy      : 'policy' name=IDENT 'for' docType=IDENT '{' setting* fieldDecl* policyRule* '}' ;

setting     : 'budget' NUM ';'                                    # budgetSetting
            | 'threshold' NUM ';'                                 # thresholdSetting
            ;

fieldDecl   : 'field' name=IDENT ':' fieldType labelList? patternSpec? 'using' toolList ';' ;

fieldType   : 'text' | 'id' | 'money' | 'date' | 'number' ;

labelList   : 'label' STR (',' STR)* ;

patternSpec : 'pattern' STR ;

toolList    : IDENT (',' IDENT)* ;

policyRule  : 'rule' name=STR 'when' cond=expr 'then' action (',' action)* ';' ;

action      : 'escalate' STR                                      # escalateAction
            | 'flag' STR                                          # flagAction
            | 'reject' STR                                        # rejectAction
            | 'accept' STR?                                       # acceptAction
            | 'retry' target=IDENT 'with' tool=IDENT              # retryAction
            | 'set' target=IDENT '=' expr                         # setAction
            | 'log' STR                                           # logAction
            ;

expr        : '-' expr                                            # negExpr
            | expr op=('*' | '/') expr                            # mulExpr
            | expr op=('+' | '-') expr                            # addExpr
            | expr op=('<' | '<=' | '>' | '>=' | '==' | '!=') expr  # cmpExpr
            | 'not' expr                                          # notExpr
            | expr 'and' expr                                     # andExpr
            | expr 'or' expr                                      # orExpr
            | fn=(IDENT | 'budget') '(' (expr (',' expr)*)? ')'   # callExpr
            | IDENT                                               # fieldExpr
            | NUM                                                 # numExpr
            | STR                                                 # strExpr
            | DATE_LIT                                            # dateExpr
            | ('true' | 'false')                                  # boolExpr
            | '(' expr ')'                                        # parenExpr
            ;

// ----------------------------------------------------------------- lexer rules

DATE_LIT      : DIGIT DIGIT DIGIT DIGIT '-' DIGIT DIGIT '-' DIGIT DIGIT ;
NUM           : DIGIT+ ('.' DIGIT+)? ;
STR           : '"' ( '\\' . | ~["\\\r\n] )* '"' ;
IDENT         : [a-zA-Z_] [a-zA-Z_0-9]* ;

LINE_COMMENT  : '//' ~[\r\n]* -> skip ;
BLOCK_COMMENT : '/*' .*? '*/' -> skip ;
WS            : [ \t\r\n]+ -> skip ;

// Any other character becomes an error token for the parser to report and recover from,
// instead of the lexer giving up.
ERROR_CHAR    : . ;

fragment DIGIT : [0-9] ;
